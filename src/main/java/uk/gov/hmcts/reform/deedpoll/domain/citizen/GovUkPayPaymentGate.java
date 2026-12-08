package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayClient;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayUnavailable;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayment;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository.PaymentRow;

import java.time.Clock;
import java.util.UUID;

/**
 * The real gate (plan 20261208, decision 7), chosen when a GOV.UK Pay key is configured and the stand-in is not
 * ({@link PaymentGateChoice}). Polled, never told: it asks GOV.UK Pay itself at submit time, and the status this
 * service last stored is never evidence.
 *
 * <p>It finds the draft's newest created payment for this citizen (V65 scopes it to the owner and the draft, so another
 * citizen's or another draft's payment is never found), reads it from GOV.UK Pay, and answers a
 * {@link VerifiedPayment} only when GOV.UK Pay's answer is for the stored id and the stored reference, its status is
 * {@code success}, and its amount equals the fee frozen onto the row when it was started (decision 3), not the
 * current setting. The currency is GBP because GOV.UK Pay takes nothing else; its answer carries no currency to check.
 *
 * <p>A payment not yet finished is {@link PaymentRefusedException.Reason#IN_PROGRESS}, not a failure. GOV.UK Pay
 * unreachable, a non-2xx answer (a 404 included: the stored id belongs to the account of the key that created it, so a
 * 404 means the key changed, not that nobody paid) or an unreadable body is {@link PaymentGateUnavailableException}.
 * The read is retried at most once, and only when GOV.UK Pay gave no answer or a 5xx.
 *
 * <p>{@link VerifiedPayment#takenAt()} is when this gate saw the payment successful: GOV.UK Pay's answer has no
 * instant of capture, and its record (found by the reference) has the rest.
 */
@Slf4j
@Component
@Conditional(PaymentGateChoice.GovUkPayChosen.class)
public class GovUkPayPaymentGate implements PaymentGate {

    /** GOV.UK Pay takes payments in pounds sterling only. */
    static final String CURRENCY = "GBP";

    private final CitizenPaymentRepository payments;
    private final GovUkPayClient pay;
    private final Clock clock;

    @Autowired
    public GovUkPayPaymentGate(CitizenPaymentRepository payments, GovUkPayClient pay) {
        this(payments, pay, Clock.systemUTC());
    }

    GovUkPayPaymentGate(CitizenPaymentRepository payments, GovUkPayClient pay, Clock clock) {
        this.payments = payments;
        this.pay = pay;
        this.clock = clock;
    }

    @Override
    public VerifiedPayment verify(String citizenUid, UUID draftId) {
        PaymentRow row = payments.latestCreated(draftId, citizenUid)
            .orElseThrow(() -> new PaymentRefusedException(PaymentRefusedException.Reason.NO_PAYMENT));
        GovUkPayment seen = read(row.govukPaymentId());
        if (!row.govukPaymentId().equals(seen.paymentId()) || !row.reference().equals(seen.reference())) {
            log.warn("GOV.UK Pay answered payment {} with another payment's id or reference",
                GovUkPayment.lastFour(row.govukPaymentId()));
            throw new PaymentRefusedException(PaymentRefusedException.Reason.OTHER_PAYMENT);
        }
        recordStatus(row, seen);
        if (!seen.succeeded()) {
            throw new PaymentRefusedException(seen.finished()
                ? PaymentRefusedException.Reason.NOT_SUCCESSFUL : PaymentRefusedException.Reason.IN_PROGRESS);
        }
        if (seen.amountPence() != row.amountPence()) {
            log.warn("GOV.UK Pay payment {} is for an amount other than the fee frozen onto it",
                GovUkPayment.lastFour(row.govukPaymentId()));
            throw new PaymentRefusedException(PaymentRefusedException.Reason.WRONG_AMOUNT);
        }
        return new VerifiedPayment(row.reference(), row.amountPence(), CURRENCY, clock.instant(), false);
    }

    /** One read, and one more only when the first had no answer or a 5xx. */
    private GovUkPayment read(String paymentId) {
        try {
            return pay.get(paymentId);
        } catch (GovUkPayUnavailable first) {
            if (!first.retryableRead()) {
                throw unavailable(first);
            }
            try {
                return pay.get(paymentId);
            } catch (GovUkPayUnavailable second) {
                throw unavailable(second);
            }
        }
    }

    private static PaymentGateUnavailableException unavailable(GovUkPayUnavailable failure) {
        log.warn("A citizen's payment could not be verified: {}", failure.getMessage());
        return new PaymentGateUnavailableException("GOV.UK Pay could not be asked");
    }

    /** The stored status is a convenience; failing to record it never changes the gate's answer. */
    private void recordStatus(PaymentRow row, GovUkPayment seen) {
        try {
            payments.recordStatus(row.id(), seen.status().wire());
        } catch (RuntimeException failure) {
            log.warn("A payment's status could not be recorded: {}", failure.getClass().getSimpleName());
        }
    }
}
