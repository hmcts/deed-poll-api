package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/**
 * A payment cannot be started or read now: no fee is set, no GOV.UK Pay key or return page is configured, GOV.UK Pay
 * could not be asked, or another start for the same draft is in flight. Fixed, citizen-safe words; answered 503.
 *
 * <p>The message is always {@link #WORDS}. Why it was refused is for the log, in fixed prose, and never here.
 */
public class CitizenPaymentUnavailableError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The words of every such refusal. */
    public static final String WORDS = "Payments cannot be taken at the moment. Please try again later.";

    public CitizenPaymentUnavailableError() {
        super(WORDS);
    }
}
