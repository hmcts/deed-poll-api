package uk.gov.hmcts.reform.deedpoll.domain.audit;

/**
 * What an audit event says happened: the trail's whole vocabulary.
 *
 * <p>Stored by {@link #name()} in {@code deedpoll_audit_event.action}, a {@code varchar(64)} with no check
 * constraint, so adding an action is a code change rather than a migration. Renaming one is not free: the
 * rows already written keep the old name for seven years, and a reader of the trail has to know both.
 *
 * <p>A read action is written only by {@link AuditTrail#recordRead}, in its own transaction, and a write action
 * only by {@link AuditTrail#record}, in the change's. The flag is what lets each refuse the other's.
 */
public enum AuditAction {
    CASE_CREATED,
    CASE_UPDATED,
    CASE_DELETED,
    /**
     * A Delivery Manager asked for the case to be deleted permanently; {@code CASE_DELETED} follows on completion.
     */
    CASE_DELETION_REQUESTED,
    /**
     * A Delivery Manager restored an application during its deletion's grace period: the request is gone, and the case
     * is visible again. Carries the request's id and reason, never its note.
     */
    CASE_DELETION_RESTORED,
    /**
     * An operator recorded that the dm-store team purged a deletion request's soft-deleted CDAM documents. Written
     * only by {@code docs/deletion/confirm-cdam-purge.sql}, under the operator's name with no actor id.
     */
    DELETION_CDAM_PURGE_CONFIRMED,
    NOTE_CREATED,
    NOTE_UPDATED,
    NOTE_DELETED,
    WITNESS_CREATED,
    WITNESS_UPDATED,
    WITNESS_DELETED,
    DOCUMENT_UPLOADED,
    DOCUMENT_CREATED,
    DOCUMENT_UPDATED,
    /**
     * The internal removal's event, and permanent document deletion's completion: recorded once, under the original
     * requester, with the request's id and reason in its detail.
     */
    DOCUMENT_DELETED,
    /**
     * A member of staff asked for a document to be deleted permanently; {@code DOCUMENT_DELETED} follows on
     * completion. Carries the request's id and reason.
     */
    DOCUMENT_DELETION_REQUESTED,
    REFERRAL_CREATED,
    REFERRAL_WITHDRAWN,
    REFERRAL_CLOSED,
    REFERRAL_CONFIRMED,
    REFERRAL_CLAIMED,
    REFERRAL_DIRECTED,
    REFERRAL_DIRECTION_REVISED,
    REFERRAL_DIRECTION_WITHDRAWN,
    REFERRAL_ASSIGNED,
    REFERRAL_SENT,
    EMAIL_SENT,
    SAVED_QUERY_CREATED,
    SAVED_QUERY_UPDATED,
    SAVED_QUERY_DELETED,
    GAZETTE_SETTINGS_CHANGED,
    GAZETTE_NOTICE_SENT,
    GAZETTE_NOTICE_RESENT,
    CCD_ATTEMPT_RECONCILED,
    CCD_ATTEMPT_RETRIED,
    PROCESS_SETTINGS_CHANGED,
    MASTER_ADDED,
    MASTER_CHANGED,
    MASTER_LINKED,
    BANK_HOLIDAY_ADDED,
    BANK_HOLIDAY_REMOVED,
    /**
     * A citizen started a draft application. Field names of the first page only, never a value; the actor is the
     * citizen's {@code uid} under the fixed name "Citizen". Page saves are not audited.
     */
    CITIZEN_DRAFT_CREATED,
    /** A citizen deleted their own draft. No fields. */
    CITIZEN_DRAFT_DELETED,
    /** The expiry sweep deleted a draft whose retention ended. The system actor; no fields. */
    CITIZEN_DRAFT_EXPIRED,
    /**
     * A citizen started a GOV.UK Pay payment for their draft. The field name {@code amountPence} and the frozen
     * amount in pence only; never the payment's id, reference or {@code next_url}. The actor is the citizen's
     * {@code uid}.
     */
    CITIZEN_PAYMENT_STARTED,
    /**
     * A citizen uploaded a file to their draft (plan 20261214-citizen-5a, decision 10). The upload question's field
     * name only; never the file's name, size, type or checksum. The actor is the citizen's {@code uid}.
     */
    CITIZEN_DOCUMENT_UPLOADED,
    /** A citizen removed a file from their draft. The field name only, as for an upload. */
    CITIZEN_DOCUMENT_REMOVED,
    /**
     * A citizen's submit queued their draft's files for the new case (plan 20261214-citizen-5a, decision 10). The
     * count only ({@code fileCount}), on the draft and owned by the case; the actor is the citizen's {@code uid}.
     */
    CITIZEN_EVIDENCE_QUEUED,
    /**
     * A member of staff sent a citizen's evidence that needed attention back to be attached again (plan
     * 20261214-citizen-5a, decision 8): the queue row, owned by its case, with {@code fromState}, {@code toState} and
     * the {@code outcome} code it had. Never a file name.
     */
    CITIZEN_EVIDENCE_RETRIED,
    /**
     * A Team leader or Delivery Manager started a draft of a guide, as a copy of its published version (plan
     * 20261218-guidance-editing, decision 11). On the guide, keyed by slug; no fields, and never the text.
     */
    GUIDE_DRAFT_STARTED,
    /** A guide's draft was saved with changes: the names of the changed fields (title, summary, blocks) only. */
    GUIDE_DRAFT_CHANGED,
    /** A guide's draft was discarded. No fields. */
    GUIDE_DRAFT_DISCARDED,
    /** A guide's draft was published as its next version: the fields that differ from the version it replaced. */
    GUIDE_PUBLISHED,
    /** An earlier version of a guide was copied into its draft. The changed fields only; nothing is published. */
    GUIDE_RESTORED,
    CASE_VIEWED(true),
    DOCUMENT_DOWNLOADED(true),
    DOCUMENT_PREVIEWED(true);

    private final boolean read;

    AuditAction() {
        this(false);
    }

    AuditAction(boolean read) {
        this.read = read;
    }

    /** Whether this records somebody looking rather than changing anything. */
    public boolean isRead() {
        return read;
    }
}
