package uk.gov.hmcts.reform.deedpoll.domain.staging;

import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;

/** A draft upload refused by one of its limits. A fixed code; nothing about the file or the caller. */
public class StagingLimitError extends ConflictError {

    private static final long serialVersionUID = 1L;

    private final StagingRefusal refusal;

    public StagingLimitError(StagingRefusal refusal) {
        // The citizen's words are CitizenDocumentRefusal's, the one place they are written; this is internal only.
        super("Draft staging limit reached: " + refusal.name());
        this.refusal = refusal;
    }

    public StagingRefusal refusal() {
        return refusal;
    }
}
