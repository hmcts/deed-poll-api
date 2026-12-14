package uk.gov.hmcts.reform.deedpoll.domain.staging;

/** Why a draft upload was refused for want of room. Each is a 409 with this code; the names are the wire's. */
public enum StagingRefusal {
    /**
     * The field already holds {@link StagingPolicy#DRAFT_FIELD_MAX_FILES} files.
     */
    DOCUMENT_LIMIT_FIELD,
    /**
     * The draft holds {@link StagingPolicy#DRAFT_MAX_FILES} files, or its bytes would pass the draft limit.
     */
    DOCUMENT_LIMIT_DRAFT,
    /** The citizen's live files across all their drafts would pass the citizen limit. */
    DOCUMENT_LIMIT_CITIZEN,
    /** Every citizen's live files together would pass the all-citizen limit. */
    DOCUMENT_CAPACITY
}
