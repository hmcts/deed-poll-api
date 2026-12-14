package uk.gov.hmcts.reform.deedpoll.domain.deletion;

/**
 * Why a deletion request was refused with a 409: a fixed code a client can branch on, and fixed words it can show.
 *
 * <p>Every refusal leaves the case exactly as it was, with no request, no inventory and no audit event. The last two
 * are a restore's ({@code POST /caseworker/application-deletions/{requestId}/restore}), which leave the request as it
 * was; admission never answers them. None of the
 * words name the applicant, echo the note or say which document, email or attempt is unresolved: a Delivery Manager
 * who needs that opens the case.
 */
public enum DeletionRefusal {
    /** The case changed after the Delivery Manager reviewed it; they review it again. */
    STALE_CONFIRMATION("This application has changed since you reviewed it. Review it again before deleting it."),
    /** The case is marked to be kept permanently, which is never silently overridden. */
    RETAINED_PERMANENTLY("This application is marked to be kept permanently and cannot be deleted."),
    /** A Gazette notice batch or request holds the case as publication evidence. */
    GAZETTE_EVIDENCE("This application is part of Gazette publication audit evidence and cannot be deleted."),
    /** A deed preparation's bytes are still retained as recovery evidence. */
    RETAINED_DEED_PAYLOAD("This application has a deed whose storage is not yet settled. "
        + "Resolve its document storage outcome before deleting the application."),
    /**
     * Evidence the applicant uploaded online is queued for the case or being attached, or needs attention (plan
     * 20261214-citizen-5a, decision 12). No file is named.
     */
    CITIZEN_EVIDENCE_UNRESOLVED("This application has evidence the applicant uploaded online that is not yet attached "
        + "to it. Wait for it to be attached, or resolve it if it needs attention, before deleting the application."),
    /** An owned staged upload still holds its bytes. */
    RETAINED_STAGED_UPLOADS("This application has staged uploads that are not yet settled. "
        + "Remove unpromoted uploads or resolve their storage outcome before deleting the application."),
    /** A supporting document's remote upload or attach is in flight or uncertain. */
    DOCUMENT_STORAGE_UNRESOLVED("A document on this application has an upload that is not yet settled. "
        + "Resolve it before deleting the application."),
    /**
     * A member of staff's permanent deletion of one of the application's documents has been admitted and has not
     * completed: it is still being carried out, or it needs attention. Its request, steps and fenced document would
     * otherwise be cascaded away with the case before anybody knew whether the document's bytes were gone.
     */
    DOCUMENT_DELETION_UNRESOLVED("A document on this application is being permanently deleted and that deletion has "
        + "not finished. Try again once it has finished, or once it has been resolved if it needs attention."),
    /** The case's CCD creation is in flight, or an unlinked case's may have reached CCD unproven. */
    CCD_CREATION_UNRESOLVED("This application's CCD case creation has not finished or needs repair. "
        + "Resolve it before deleting the application."),
    /** An email about the case has been claimed or started sending and its outcome is not yet recorded. */
    EMAIL_SEND_UNRESOLVED("An email about this application is being sent. Try again once it has settled."),
    /** The same key was sent with a different body. */
    KEY_REUSED("This Idempotency-Key was already used for a different deletion request on this application."),
    /** The application already has a deletion request, for the other reason. */
    CONFLICTING_REASON("This application already has a deletion request for a different reason."),
    /**
     * Restore only: the request's grace period has ended, so the application can no longer be restored, though
     * cleanup has not yet started.
     */
    RESTORE_WINDOW_CLOSED("The time to restore this application has passed. It can no longer be restored."),
    /** Restore only: the deletion worker has started, or finished, removing the application. */
    CLEANUP_STARTED("This application is already being deleted. It can no longer be restored.");

    private final String message;

    DeletionRefusal(String message) {
        this.message = message;
    }

    /** The fixed words, safe to show and to log. */
    public String message() {
        return message;
    }
}
