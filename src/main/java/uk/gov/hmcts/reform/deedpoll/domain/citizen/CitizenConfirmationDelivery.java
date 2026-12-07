package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gov.hmcts.reform.deedpoll.notify.CitizenConfirmationSender;
import uk.gov.hmcts.reform.deedpoll.notify.NotificationFailure;
import uk.gov.hmcts.reform.deedpoll.notify.SendOutcome;

import java.util.Optional;
import java.util.UUID;

/**
 * Sends the citizen confirmation ledger's pending rows: once after a submit commits, and on
 * {@link CitizenConfirmationDrain}'s timer.
 *
 * <p><strong>Outside any caller transaction.</strong> Each step is {@link CitizenConfirmationTransactions}' own
 * commit and the Notify call sits between commits: claim, content read, {@code Sending}, the one call, its outcome.
 * A lost commit of {@code Sending} stops the row before anything is sent; a lost outcome leaves it {@code Sending},
 * which the next drain fails once its lease ends, and never resends.
 */
@Slf4j
@Service
public class CitizenConfirmationDelivery {

    /**
     * At most this many rows per drain.
     */
    public static final int DEFAULT_LIMIT = 25;

    private final CitizenConfirmationTransactions transactions;
    private final CitizenConfirmationSender sender;

    public CitizenConfirmationDelivery(CitizenConfirmationTransactions transactions,
                                       CitizenConfirmationSender sender) {
        this.transactions = transactions;
        this.sender = sender;
    }

    public int drain() {
        return drain(DEFAULT_LIMIT);
    }

    /**
     * One bounded drain.
     *
     * @return how many emails Notify accepted
     * @throws IllegalStateException inside a transaction, where a claim would not be committed before the call
     */
    public int drain(int limit) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The citizen confirmation drain must run outside a transaction");
        }
        transactions.failAbandoned();
        int sent = 0;
        for (UUID id : transactions.candidates(limit)) {
            Optional<CitizenConfirmationTransactions.Claim> claimed = transactions.claim(id);
            if (claimed.isPresent() && deliver(claimed.get())) {
                sent++;
            }
        }
        return sent;
    }

    private boolean deliver(CitizenConfirmationTransactions.Claim claim) {
        Optional<CitizenConfirmationTransactions.Content> content;
        try {
            content = transactions.content(claim);
        } catch (RuntimeException failure) {
            // Before Sending, so nothing was sent and another attempt is safe.
            log.warn("Citizen confirmation {} could not be prepared ({})", claim.id(), failure.getClass().getName());
            return transactions.complete(claim, SendOutcome.failed(NotificationFailure.TEMPORARY,
                                                                   "Could not prepare the email"));
        }
        if (content.isEmpty()) {
            transactions.skip(claim);
            return false;
        }
        // Not caught: an uncertain commit cannot authorise a send.
        if (!transactions.startSend(claim)) {
            log.error("Citizen confirmation {} send authority rejected for attempt {}; nothing sent", claim.id(),
                      claim.attempt());
            return false;
        }
        CitizenConfirmationTransactions.Content email = content.get();
        SendOutcome outcome;
        try {
            outcome = sender.send(email.templateId(), email.recipient(), email.personalisation(), claim.id());
        } catch (RuntimeException failure) {
            log.error("Citizen confirmation {} delivery outcome is uncertain ({})", claim.id(),
                      failure.getClass().getName());
            outcome = SendOutcome.failed(NotificationFailure.TECHNICAL,
                                         "Delivery outcome is uncertain; investigate before any resend");
        }
        return transactions.complete(claim, outcome);
    }
}
