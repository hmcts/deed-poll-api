package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/** No payment gate can answer: GOV.UK Pay is not onboarded here. A submit answers a citizen-safe 503. */
public class PaymentGateUnavailableException extends RuntimeException {

    public PaymentGateUnavailableException() {
        super("no payment gate is configured");
    }
}
