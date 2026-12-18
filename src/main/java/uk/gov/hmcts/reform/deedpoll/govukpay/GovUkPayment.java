package uk.gov.hmcts.reform.deedpoll.govukpay;

/**
 * What GOV.UK Pay says about one payment: only the fields this service decides anything on.
 *
 * <p>{@link #toString()} prints the id's last four characters and the state only. {@code nextUrl} is where the
 * citizen pays and is as good as a session for that payment, so it is never printed; the reference is ours, but
 * printing it would let a log line be matched to a payment row.
 *
 * @param paymentId   GOV.UK Pay's id for the payment
 * @param amountPence the amount GOV.UK Pay holds, in pence
 * @param reference   the reference this service sent when it created the payment
 * @param status      {@code state.status}
 * @param finished    {@code state.finished}: the journey is over, which is not the same as paid
 * @param nextUrl     {@code _links.next_url.href}, the page the citizen pays on; null once it can no longer be used
 */
public record GovUkPayment(String paymentId, long amountPence, String reference, GovUkPayStatus status,
                           boolean finished, String nextUrl) {

    /** Whether GOV.UK Pay reports the money as taken. */
    public boolean succeeded() {
        return status == GovUkPayStatus.SUCCESS;
    }

    @Override
    public String toString() {
        return "GovUkPayment[payment=" + lastFour(paymentId) + ", status=" + status.wire() + ", finished=" + finished
            + "]";
    }

    /**
     * The only form in which a payment id may be logged or put in an error: its last four characters.
     */
    public static String lastFour(String paymentId) {
        if (paymentId == null || paymentId.isEmpty()) {
            return "(none)";
        }
        return "…" + paymentId.substring(Math.max(0, paymentId.length() - 4));
    }
}
