package uk.gov.hmcts.reform.deedpoll.domain.staging;

import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;

/** A draft upload refused by one of its limits. Fixed words; nothing about the file or the caller. */
public class StagingLimitError extends ConflictError {

    private static final long serialVersionUID = 1L;

    private final StagingRefusal refusal;

    public StagingLimitError(StagingRefusal refusal) {
        super(switch (refusal) {
            case DOCUMENT_LIMIT_FIELD -> "This question already has the most files it can hold";
            case DOCUMENT_LIMIT_DRAFT -> "This application already has the most files it can hold";
            case DOCUMENT_LIMIT_CITIZEN -> "Your saved applications already hold the most files they can";
            case DOCUMENT_CAPACITY -> "Uploads are not available at the moment. Try again later";
        });
        this.refusal = refusal;
    }

    public StagingRefusal refusal() {
        return refusal;
    }
}
