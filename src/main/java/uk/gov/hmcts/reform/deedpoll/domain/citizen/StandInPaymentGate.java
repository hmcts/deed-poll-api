package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * A NON-PRODUCTION stand-in for GOV.UK Pay, present only while {@code deedpoll.citizen.payment.stand-in=true}
 * ({@code CITIZEN_PAYMENT_STAND_IN}; the chart sets it in AAT and preview only, and a test fails the build if any other
 * values file does). It applies {@link PaymentGate}'s whole contract to a payment recorded in {@link StandInPayments}
 * for this citizen and draft, against a fixed placeholder fee, so a tester cannot invent evidence for another draft.
 */
@Component
@ConditionalOnProperty(name = "deedpoll.citizen.payment.stand-in", havingValue = "true")
public class StandInPaymentGate implements PaymentGate {

    /** The stand-in's fee, in pence. A placeholder: the real fee is not decided here. */
    public static final long STAND_IN_FEE_PENCE = 1300;

    private static final Logger LOG = LoggerFactory.getLogger(StandInPaymentGate.class);

    private final StandInPayments payments;

    public StandInPaymentGate(StandInPayments payments) {
        this.payments = payments;
    }

    @Override
    public VerifiedPayment verify(String citizenUid, UUID draftId) {
        StandInPayments.Recorded recorded = payments.find(citizenUid, draftId);
        if (recorded == null) {
            throw new PaymentRefusedException(PaymentRefusedException.Reason.NO_PAYMENT);
        }
        if (!recorded.successful()) {
            throw new PaymentRefusedException(PaymentRefusedException.Reason.NOT_SUCCESSFUL);
        }
        if (recorded.amountPence() != STAND_IN_FEE_PENCE) {
            throw new PaymentRefusedException(PaymentRefusedException.Reason.WRONG_AMOUNT);
        }
        if (!"GBP".equals(recorded.currency())) {
            throw new PaymentRefusedException(PaymentRefusedException.Reason.WRONG_CURRENCY);
        }
        VerifiedPayment verified = new VerifiedPayment(recorded.reference(), recorded.amountPence(),
            recorded.currency(), recorded.takenAt(), true);
        LOG.info("Stand-in payment verified (not a real payment): {}", verified);
        return verified;
    }
}
