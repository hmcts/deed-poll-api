package uk.gov.hmcts.reform.deedpoll.storage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gov.hmcts.reform.deedpoll.ccd.CaseDocumentsEvent;
import uk.gov.hmcts.reform.deedpoll.ccd.CcdLinkingRule;
import uk.gov.hmcts.reform.deedpoll.ccd.SupportingDocumentReference;
import uk.gov.hmcts.reform.deedpoll.domain.UpstreamFailureError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.documents.DocumentOwner;
import uk.gov.hmcts.reform.deedpoll.domain.documents.DocumentUpload;
import uk.gov.hmcts.reform.deedpoll.domain.documents.RemoteDocumentUploads;
import uk.gov.hmcts.reform.deedpoll.domain.documents.StorageReceipt;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPollSupportingDocument;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DocumentStorageState;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * One caseworker upload into CDAM, from the row's claim to its attachment to the case (plan 03a, task 4).
 *
 * <p><strong>Nothing remote is called inside a transaction.</strong> Each step is committed by
 * {@link DocumentStorageStates} before the next call goes out, so a crash at any point leaves the row in the state
 * that says what may have happened, and a caller already in a transaction is refused rather than joined.
 *
 * <ol>
 *   <li>Claim: the row is committed {@code UploadPending}, after the case-not-ready check, which sends nothing.</li>
 *   <li>Upload: {@code Uploaded} with the CDAM id and the hash token; {@code Failed} when nothing can have been stored;
 *       {@code UploadUncertain} when the answer was lost. A lost answer earns one fresh upload, from this request,
 *       which still holds the bytes (flag 2); a second lost answer stays {@code UploadUncertain}, and there is never a
 *       third.</li>
 *   <li>Attach: the case's document event, carrying the hash, which data-store attaches with. {@code Attached} clears
 *       the token. A refusal, or an event that never reached the submission, is {@code Failed} from {@code Uploaded}
 *       -- the case cannot carry the document -- and a lost answer is {@code AttachUncertain}, which is retried once,
 *       because CDAM skips a document already attached to the same case. The event's handler makes the move to
 *       {@code Attached} itself, inside the event's transaction, so every failure reads the row first.</li>
 * </ol>
 *
 * <p>Log lines name the document and the state and are otherwise fixed prose: never the token, never a message from
 * the far side (decision 8).
 */
@Component
@ConditionalOnProperty(name = DocumentStoreProperties.STORE_PROPERTY, havingValue = DocumentStoreProperties.CDAM)
public class CdamDocumentUploads implements RemoteDocumentUploads {

    /** How many times one request submits the attach: the first, and one retry after a lost answer. */
    static final int MAX_ATTACH_SUBMISSIONS = 2;

    static final String UPLOAD_REFUSED =
        "The document store did not take this document, so nothing was stored. Try again.";
    static final String UPLOAD_LOST =
        "The document store's answer to this upload was lost twice. It has been kept as uncertain and will not be "
            + "used; upload the file again as a new document.";
    static final String ATTACH_REFUSED =
        "The document was uploaded but CCD did not take it onto the case, so it will not be used. Try again.";
    static final String ATTACH_LOST =
        "The document was uploaded but CCD's answer was lost. It has been kept and is not yet available.";

    private static final Logger LOG = LoggerFactory.getLogger(CdamDocumentUploads.class);

    private final DocumentStorageStates states;
    private final CdamDocumentStore store;
    private final CaseDocumentsEvent event;

    public CdamDocumentUploads(DocumentStorageStates states, CdamDocumentStore store, CaseDocumentsEvent event) {
        this.states = states;
        this.store = store;
        this.event = event;
    }

    @Override
    public DeedPollSupportingDocument upload(DocumentUpload upload, AuditActor actor) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A CDAM upload must not be called inside a transaction");
        }
        DocumentStorageStates.Claim claim = states.claim(upload, actor);
        send(upload, claim);
        return attach(claim, false);
    }

    /** Continue the existing identity; failed or ambiguous claims are parked, never uploaded afresh. */
    public void continuePrepared(String caseId, String documentId, DocumentUpload upload) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A CDAM upload must not be called inside a transaction");
        }
        DocumentStorageStates.Claim claim = states.claimPrepared(caseId, documentId);
        if (states.stateOf(claim) == DocumentStorageState.Attached) {
            return;
        }
        try {
            send(upload, claim);
            attach(claim, false);
        } catch (UpstreamFailureError failure) {
            throw new UpstreamFailureError("This document could not be confirmed in document storage. "
                + "Its preparation has been kept; review its storage outcome before retrying.", failure);
        }
    }

    /**
     * The citizen evidence job's upload (plan 20261214-citizen-5a, decision 8): {@link #continuePrepared}'s claim and
     * send, then the attach, except that an event that never reached the submission leaves the row {@code Uploaded}
     * rather than {@code Failed}, so a CCD outage between the upload and the attach is retried by
     * {@link #attachQueued} without sending the file again. Throws whatever stopped it; the caller decides by reading
     * the row.
     */
    public void uploadQueued(String caseId, String documentId, DocumentUpload upload) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A CDAM upload must not be called inside a transaction");
        }
        DocumentStorageStates.Claim claim = states.claimPrepared(caseId, documentId);
        if (states.stateOf(claim) == DocumentStorageState.Attached) {
            return;
        }
        send(upload, claim);
        attach(claim, true);
    }

    /**
     * The attach alone, for a row whose bytes are already in CDAM ({@code Uploaded} or {@code AttachUncertain}): the
     * case's document event again, with the row's hash token. It never sends the file. Any other state is refused
     * before anything is called. As in {@link #uploadQueued}, an event that never reached the submission moves
     * nothing.
     *
     * @throws uk.gov.hmcts.reform.deedpoll.domain.ConflictError if the row is not awaiting its attach
     */
    public void attachQueued(String caseId, String documentId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A CDAM attach must not be called inside a transaction");
        }
        attach(states.claimAttach(caseId, documentId), true);
    }

    private void send(DocumentUpload upload, DocumentStorageStates.Claim claim) {
        while (true) {
            StorageReceipt receipt;
            try {
                receipt = store.save(upload.toStore(claim.owner()));
            } catch (CdamUploadFailure failure) {
                if (!failure.mayHaveStored()) {
                    states.failed(claim);
                    LOG.warn("CDAM upload of document {} refused; now Failed: {}", claim.documentId(),
                        failure.getMessage());
                    throw new UpstreamFailureError(UPLOAD_REFUSED);
                }
                states.uploadUncertain(claim);
                LOG.warn("CDAM upload of document {} uncertain: {}", claim.documentId(), failure.getMessage());
                if (states.uploadAgain(claim)) {
                    continue;
                }
                LOG.warn("CDAM upload of document {} stays UploadUncertain", claim.documentId());
                throw new UpstreamFailureError(UPLOAD_LOST);
            }
            states.uploaded(claim, UUID.fromString(receipt.storageKey()), receipt.hashToken().orElseThrow());
            return;
        }
    }

    /**
     * Submits the event, and reads the row after any failure before deciding anything: the event's handler moves the
     * row to {@code Attached} inside the event's own transaction (task 5), so a row that says so is an answer that
     * got lost on the way back, not a failure, whatever the exception said.
     */
    private DeedPollSupportingDocument attach(DocumentStorageStates.Claim claim, boolean keepWhenNotSubmitted) {
        for (int submission = 1; submission <= MAX_ATTACH_SUBMISSIONS; submission++) {
            // A local read failure is not evidence that a CCD submission may have happened.
            List<SupportingDocumentReference> references;
            try {
                references = states.references(claim);
            } catch (IllegalStateException failure) {
                // A previous submission can commit between the failed answer and this retry's read.
                if (states.stateOf(claim) == DocumentStorageState.Attached) {
                    return states.attached(claim);
                }
                throw failure;
            }
            try {
                event.submit(claim.caseReference(), references);
            } catch (RuntimeException failure) {
                Optional<DeedPollSupportingDocument> recovered =
                    recoverAttachment(claim, submission, failure, keepWhenNotSubmitted);
                if (recovered.isPresent()) {
                    return recovered.get();
                }
                continue;
            }
            DeedPollSupportingDocument attached = states.attached(claim);
            LOG.info("Document {} attached to its CCD case", claim.documentId());
            return attached;
        }
        LOG.warn("Attach of document {} stays AttachUncertain", claim.documentId());
        throw new UpstreamFailureError(ATTACH_LOST);
    }

    private Optional<DeedPollSupportingDocument> recoverAttachment(
        DocumentStorageStates.Claim claim, int submission, RuntimeException failure, boolean keepWhenNotSubmitted
    ) {
        DocumentStorageState state = states.stateOf(claim);
        if (state == DocumentStorageState.Attached) {
            LOG.info("Document {} attached to its CCD case; the event's answer was lost ({})",
                claim.documentId(), failure.getClass().getSimpleName());
            return Optional.of(states.attached(claim));
        }
        if (state != DocumentStorageState.Uploaded && state != DocumentStorageState.AttachUncertain) {
            LOG.warn("Attach of document {} stopped in state {}", claim.documentId(), state);
            throw new UpstreamFailureError(
                "The document is no longer awaiting attachment. Review its storage outcome before retrying.");
        }
        if (failure instanceof CaseDocumentsEvent.NotSubmitted && keepWhenNotSubmitted) {
            LOG.warn("Attach of document {} not submitted; stays {}", claim.documentId(), state);
            throw new UpstreamFailureError(ATTACH_LOST);
        }
        if (failure instanceof CaseDocumentsEvent.NotSubmitted) {
            throw notAttached(claim, state, failure.getMessage());
        }
        if (CcdLinkingRule.classify(failure) == CcdLinkingRule.SubmitFailure.REFUSED) {
            throw notAttached(claim, state, "CCD refused the event");
        }
        if (state == DocumentStorageState.Uploaded) {
            states.attachUncertain(claim);
        }
        LOG.warn("Attach of document {} uncertain after submission {} ({})", claim.documentId(), submission,
            failure.getClass().getSimpleName());
        return Optional.empty();
    }

    /**
     * Takes a deleted document off its CCD case: the event again, with every attached document but this one, so the
     * event's snapshot and data-store's search index stop carrying it (task 5).
     *
     * <p>The list is read now, inside the delete's transaction; the event is sent by the returned work, which the
     * caller runs once that transaction commits. Nothing for a row the case never carried. Best effort, like the soft
     * delete it goes ahead of: the row is gone either way, and the view composes the case's documents from the rows,
     * so a lost event leaves only the snapshot and the index stale until the next one. Logged by exception class
     * alone.
     */
    @Override
    public Runnable removal(DeedPollSupportingDocument document) {
        Optional<String> caseReference = DocumentOwner.of(document.getDeedPoll()).ccdCaseReference();
        if (document.getStorageState() != DocumentStorageState.Attached || caseReference.isEmpty()) {
            return () -> {
            };
        }
        String documentId = document.getId();
        List<SupportingDocumentReference> remaining =
            states.referencesWithout(document.getDeedPoll().getId(), documentId);
        return () -> {
            try {
                event.submit(caseReference.get(), remaining);
                LOG.info("Deleted document {} taken off its CCD case", documentId);
            } catch (RuntimeException failure) {
                LOG.warn("Deleted document {} but could not take it off its CCD case ({})", documentId,
                    failure.getClass().getSimpleName());
            }
        };
    }

    /**
     * The attach did not happen from this attempt. From {@code Uploaded} nothing reached the case, so the row is
     * {@code Failed}; from {@code AttachUncertain} an earlier submission may have, so the row keeps that state.
     */
    private UpstreamFailureError notAttached(DocumentStorageStates.Claim claim, DocumentStorageState state,
                                             String why) {
        if (state == DocumentStorageState.Uploaded) {
            states.failed(claim);
            LOG.warn("Attach of document {} not made; now Failed: {}", claim.documentId(), why);
            return new UpstreamFailureError(ATTACH_REFUSED);
        }
        LOG.warn("Attach of document {} not made; stays AttachUncertain: {}", claim.documentId(), why);
        return new UpstreamFailureError(ATTACH_LOST);
    }
}
