package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/** A draft write the draft's current state forbids. The words are fixed and say nothing the caller sent. */
public class CitizenDraftConflictError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final CitizenDraftRefusal refusal;

    public CitizenDraftConflictError(CitizenDraftRefusal refusal, String message) {
        super(message);
        this.refusal = refusal;
    }

    public CitizenDraftRefusal refusal() {
        return refusal;
    }
}
