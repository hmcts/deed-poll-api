package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/**
 * No payment gate can answer: GOV.UK Pay is not onboarded here, or could not be asked. A submit answers a
 * citizen-safe 503. The message is fixed prose and never carries a payment id, a reference or a uid.
 */
public class PaymentGateUnavailableException extends RuntimeException {

    public PaymentGateUnavailableException() {
        super("no payment gate is configured");
    }

    public PaymentGateUnavailableException(String why) {
        super(why);
    }
}
