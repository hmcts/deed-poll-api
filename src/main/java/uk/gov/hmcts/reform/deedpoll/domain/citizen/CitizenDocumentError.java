package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/**
 * A citizen's document operation refused with one of {@link CitizenDocumentRefusal}'s fixed codes and words.
 */
public class CitizenDocumentError extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final CitizenDocumentRefusal refusal;

    public CitizenDocumentError(CitizenDocumentRefusal refusal) {
        super(refusal.words());
        this.refusal = refusal;
    }

    public CitizenDocumentRefusal refusal() {
        return refusal;
    }
}
