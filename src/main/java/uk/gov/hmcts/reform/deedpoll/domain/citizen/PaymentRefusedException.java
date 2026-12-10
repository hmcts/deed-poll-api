package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/**
 * The gate looked and the application is not paid for: there is no payment for this citizen and draft, or it fails a
 * check of {@link PaymentGate}'s contract. Carries a fixed {@link Reason}, never a reference, uid or amount.
 */
public class PaymentRefusedException extends RuntimeException {

    /** Why a payment was refused. */
    public enum Reason {
        NO_PAYMENT,
        /** The payment has not finished: the citizen may still be paying. Not a failure. */
        IN_PROGRESS,
        NOT_SUCCESSFUL,
        /** The provider answered for a payment other than the one stored for this draft. */
        OTHER_PAYMENT,
        WRONG_AMOUNT,
        WRONG_CURRENCY
    }

    private final Reason reason;

    public PaymentRefusedException(Reason reason) {
        super("payment refused: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
