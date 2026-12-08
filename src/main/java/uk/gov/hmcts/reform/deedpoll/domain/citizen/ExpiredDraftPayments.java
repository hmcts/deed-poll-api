package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayClient;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayUnavailable;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayment;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository.PaymentRow;

/**
 * What {@link CitizenDraftExpiry} needs to know about payments (plan 20261208, decision 9). An expired draft whose
 * payment is paid, or not known to have ended unpaid, is never deleted ({@link CitizenApplicationRepository}'s
 * {@code HOLDS_MONEY}). A payment the citizen abandoned stays "not finished" in the stored status until somebody asks
 * GOV.UK Pay, so {@link #refresh} asks, a bounded number per run, and records what it says; a payment that has since
 * ended unpaid then frees its draft for the next batch. Without a key nothing is asked and every such draft is kept.
 * A claim left {@code creating} by a stopped pod is abandoned first, so it cannot hold an expired draft for ever.
 *
 * <p>Never inside a transaction (GOV.UK Pay is remote), never throws for one payment, and logs no uid, reference or
 * whole payment id.
 */
@Slf4j
@Component
public class ExpiredDraftPayments {

    /** The most payments one expiry run asks GOV.UK Pay about. */
    static final int REFRESH_PER_RUN = 25;

    private final CitizenPaymentRepository payments;
    private final CitizenApplicationRepository drafts;
    private final GovUkPayClient pay;

    public ExpiredDraftPayments(CitizenPaymentRepository payments, CitizenApplicationRepository drafts,
                                GovUkPayClient pay) {
        this.payments = payments;
        this.drafts = drafts;
        this.pay = pay;
    }

    /**
     * Asks GOV.UK Pay about up to {@link #REFRESH_PER_RUN} unfinished payments of expired, unsubmitted drafts.
     *
     * @return how many statuses were read
     */
    public int refresh() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Expired drafts' payments must be refreshed outside any transaction");
        }
        payments.abandonStaleClaims(CitizenPaymentService.STALE_CLAIM_SECONDS);
        if (!pay.configured()) {
            return 0;
        }
        int read = 0;
        for (PaymentRow row : payments.unsettledForExpiredDrafts(REFRESH_PER_RUN)) {
            try {
                GovUkPayment seen = pay.get(row.govukPaymentId());
                if (row.govukPaymentId().equals(seen.paymentId()) && row.reference().equals(seen.reference())) {
                    payments.recordStatus(row.id(), seen.status().wire());
                    read++;
                } else {
                    payments.markAsked(row.id());
                    log.warn("GOV.UK Pay answered payment {} with another payment's id or reference",
                        GovUkPayment.lastFour(row.govukPaymentId()));
                }
            } catch (GovUkPayUnavailable failure) {
                log.warn("An expired draft's payment {} could not be read: {}",
                    GovUkPayment.lastFour(row.govukPaymentId()), failure.getMessage());
                // Asked either way, so one payment that keeps failing cannot hold the head of the queue for ever.
                payments.markAsked(row.id());
                if (failure.retryableRead()) {
                    // GOV.UK Pay is not answering: the rest would fail the same way. The next run tries again.
                    break;
                }
            }
        }
        return read;
    }

    /** Expired, unsubmitted drafts kept because their payment was last seen successful. */
    public int countPaid() {
        return drafts.countPaidExpired();
    }
}
