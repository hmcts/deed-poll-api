package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import java.time.Instant;
import java.util.Objects;

/**
 * What a {@link PaymentGate} answers once a payment is verified: the payment's merchant reference (the replay key
 * the submission row keeps), its payment id (GOV.UK Pay's own id, or the stand-in's recorded reference, written to the
 * case's Fee reference), the amount in pence, its currency and when it was taken. Whether the payment is a stand-in's
 * is carried too, so the case's payment evidence can say so.
 *
 * <p>The reference and the payment id are evidence, not secrets, but the reference is logged only as
 * {@link #lastFour()}, the payment id is not logged at all, and neither appears whole in {@link #toString()}.
 */
public record VerifiedPayment(String reference, String paymentId, long amountPence, String currency,
                              Instant takenAt, boolean standIn) {

    public VerifiedPayment {
        Objects.requireNonNull(reference, "reference");
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(takenAt, "takenAt");
        if (reference.isBlank()) {
            throw new IllegalArgumentException("a verified payment has a reference");
        }
        if (paymentId.isBlank()) {
            throw new IllegalArgumentException("a verified payment has a payment id");
        }
    }

    /** The last four characters of the reference (all of it when shorter), the most a log line may carry. */
    public String lastFour() {
        return reference.length() <= 4 ? reference : reference.substring(reference.length() - 4);
    }

    @Override
    public String toString() {
        return "VerifiedPayment[reference=…" + lastFour() + ", amountPence=" + amountPence + ", currency=" + currency
            + ", standIn=" + standIn + "]";
    }
}
