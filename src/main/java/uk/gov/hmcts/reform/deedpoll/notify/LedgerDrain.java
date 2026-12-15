package uk.gov.hmcts.reform.deedpoll.notify;

import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * The bounded drain loop the Master email and citizen confirmation ledgers share: refuse a caller's transaction
 * (a claim would not be committed before the Notify call), fail what was abandoned, then claim and deliver each
 * candidate in turn.
 */
public final class LedgerDrain {

    private LedgerDrain() {
    }

    /**
     * Drains one bounded batch.
     *
     * @param ledger what is drained, for the refusal's words
     * @param deliverOne claims and delivers one row, answering whether Notify accepted its email
     * @return how many emails Notify accepted
     * @throws IllegalStateException inside a transaction
     */
    public static int run(String ledger, int limit, Runnable failAbandoned, IntFunction<List<UUID>> candidates,
                          Predicate<UUID> deliverOne) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The " + ledger + " drain must run outside a transaction");
        }
        failAbandoned.run();
        int sent = 0;
        for (UUID id : candidates.apply(limit)) {
            if (deliverOne.test(id)) {
                sent++;
            }
        }
        return sent;
    }
}
