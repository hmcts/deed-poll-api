package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import uk.gov.hmcts.reform.deedpoll.domain.staging.StagingRefusal;

/**
 * Why a citizen's document operation was refused (plan 20261214-citizen-5a, decisions 1, 3, 4 and 13): the code a
 * client branches on, and the HTTP status it is answered with. The names are the wire's; never rename one.
 */
public enum CitizenDocumentRefusal {
    /** The declared type is not one of the five accepted. */
    DOCUMENT_TYPE(400, "Upload a PDF, JPG, PNG, TIFF or DOCX file"),
    /** The file is over 7 MB. */
    DOCUMENT_TOO_LARGE(400, "The selected file must be smaller than 7MB"),
    /** The file's contents do not match its type, or it is password-protected or active. */
    DOCUMENT_CONTENT(400, "The selected file cannot be uploaded. Upload a PDF, JPG, PNG, TIFF or DOCX file"),
    /** No file, or an empty one. */
    DOCUMENT_EMPTY(400, "The selected file is empty"),
    /** The field already holds the most files it can. */
    DOCUMENT_LIMIT_FIELD(409, "This question already has the most files it can hold"),
    /** The draft already holds the most files, or bytes, it can. */
    DOCUMENT_LIMIT_DRAFT(409, "This application already has the most files it can hold"),
    /** The citizen's drafts together already hold the most bytes they can. */
    DOCUMENT_LIMIT_CITIZEN(409, "Your saved applications already hold the most files they can"),
    /** Every citizen's uploads together have filled the capacity. */
    DOCUMENT_CAPACITY(409, "Uploads are not available at the moment. Try again later"),
    /**
     * The {@code Idempotency-Key} was already used for a different file, or for one since removed.
     */
    OPERATION_REUSED(409, "This upload was already used for a different file. Start the upload again"),
    /** Uploads are switched off in this environment. */
    DOCUMENT_UPLOAD_UNAVAILABLE(503, "Uploading files is not available at the moment. Try again later");

    private final int status;
    private final String words;

    CitizenDocumentRefusal(int status, String words) {
        this.status = status;
        this.words = words;
    }

    /** The HTTP status the refusal is answered with. */
    public int status() {
        return status;
    }

    /** The fixed words: nothing the caller sent, never a file name, size or parser diagnostic. */
    public String words() {
        return words;
    }

    /** The citizen's code for one of the staging limits. */
    public static CitizenDocumentRefusal of(StagingRefusal limit) {
        return switch (limit) {
            case DOCUMENT_LIMIT_FIELD -> DOCUMENT_LIMIT_FIELD;
            case DOCUMENT_LIMIT_DRAFT -> DOCUMENT_LIMIT_DRAFT;
            case DOCUMENT_LIMIT_CITIZEN -> DOCUMENT_LIMIT_CITIZEN;
            case DOCUMENT_CAPACITY -> DOCUMENT_CAPACITY;
        };
    }
}
