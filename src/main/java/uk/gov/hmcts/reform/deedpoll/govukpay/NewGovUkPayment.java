package uk.gov.hmcts.reform.deedpoll.govukpay;

/**
 * The body of {@code POST /v1/payments}, every value chosen by this service rather than by a request.
 *
 * <p>No email, name or other applicant detail is sent: the reference is a random value this service generates, and
 * the description is fixed text. {@link #toString()} prints the amount only.
 *
 * @param amountPence the fee frozen onto the payment, in pence
 * @param reference   this service's random, non-identifying reference for the payment
 * @param description fixed text the citizen sees on GOV.UK Pay's pages
 * @param returnUrl   where GOV.UK Pay sends the citizen afterwards, built from configuration
 */
public record NewGovUkPayment(long amountPence, String reference, String description, String returnUrl) {

    /** GOV.UK Pay's own upper bound on an amount, £100,000. */
    static final long MAX_AMOUNT_PENCE = 10_000_000L;
    static final int MAX_TEXT_LENGTH = 255;
    static final int MAX_RETURN_URL_LENGTH = 2000;

    public NewGovUkPayment {
        if (amountPence < 1 || amountPence > MAX_AMOUNT_PENCE) {
            throw new IllegalArgumentException("amountPence must be between 1 and " + MAX_AMOUNT_PENCE);
        }
        requireText("reference", reference, MAX_TEXT_LENGTH);
        requireText("description", description, MAX_TEXT_LENGTH);
        requireText("returnUrl", returnUrl, MAX_RETURN_URL_LENGTH);
    }

    @Override
    public String toString() {
        return "NewGovUkPayment[amountPence=" + amountPence + "]";
    }

    private static void requireText(String name, String value, int max) {
        if (value == null || value.isBlank() || value.length() > max) {
            throw new IllegalArgumentException(name + " must be 1 to " + max + " characters");
        }
    }
}
