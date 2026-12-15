package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/**
 * A submit cannot proceed because this environment is not set up for it: case creation is off (prod) or no payment
 * gate is configured. Fixed, citizen-safe words; answered 503, with nothing written.
 */
public class CitizenSubmitUnavailableError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** The words of every such refusal. */
    public static final String WORDS = "Online applications cannot be submitted yet. Please try again later.";

    public CitizenSubmitUnavailableError() {
        super(WORDS);
    }
}
