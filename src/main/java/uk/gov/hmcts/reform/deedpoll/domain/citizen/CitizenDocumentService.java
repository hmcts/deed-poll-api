package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.springframework.stereotype.Service;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntry;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadContentPolicy;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadPolicy;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadedFile;
import uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField;
import uk.gov.hmcts.reform.deedpoll.domain.staging.OwnedStaging;
import uk.gov.hmcts.reform.deedpoll.domain.staging.OwnedStaging.DraftAdmission;
import uk.gov.hmcts.reform.deedpoll.domain.staging.OwnedStaging.DraftFile;
import uk.gov.hmcts.reform.deedpoll.domain.staging.StageOwner;
import uk.gov.hmcts.reform.deedpoll.domain.staging.StagingLimitError;
import uk.gov.hmcts.reform.deedpoll.domain.staging.StagingOperationReusedError;
import uk.gov.hmcts.reform.deedpoll.domain.staging.StagingPolicy;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;

import java.util.List;
import java.util.UUID;

/**
 * A citizen's evidence on their own draft (plan 20261214-citizen-5a, decisions 1 to 5, 10 and 13): upload, list and
 * remove, through the owned staging seam with the draft as owner. Every operation is for the caller's own live,
 * unsubmitted draft; anything else is {@link CitizenDraftService#NOT_FOUND}.
 *
 * <p>Checks come in a fixed order: staging switched on (else {@code DOCUMENT_UPLOAD_UNAVAILABLE}), the draft, the
 * {@code Idempotency-Key}, the field, then the file (empty, type, size, content), and only then is anything stored.
 * A refusal is a fixed code and fixed words. Nothing here logs or audits a file name, size, type, checksum or uid:
 * the audit event names the field only.
 */
@Service
public class CitizenDocumentService {

    /** The words of a file that is not one of the draft's. */
    public static final String DOCUMENT_NOT_FOUND = "File not found";

    /** The longest stored file name; a longer one is shortened, keeping its start. */
    static final int MAX_NAME_LENGTH = 255;

    /** The name a file with no usable name is stored under. */
    static final String UNNAMED = "document";

    private final StagingPolicy policy;
    private final OwnedStaging staging;
    private final CitizenApplicationRepository drafts;
    private final AuditTrail audit;

    public CitizenDocumentService(StagingPolicy policy, OwnedStaging staging, CitizenApplicationRepository drafts,
                                  AuditTrail audit) {
        this.policy = policy;
        this.staging = staging;
        this.drafts = drafts;
        this.audit = audit;
    }

    /**
     * What an upload did.
     *
     * @param file the stored file
     * @param created true for a new file, false for a replay of the same {@code Idempotency-Key} and bytes
     */
    public record Uploaded(DraftFile file, boolean created) {
    }

    /**
     * Stores one file on the caller's draft.
     *
     * @param field the {@code field} part's values as sent; exactly one, naming an {@link EvidenceField}
     * @param idempotencyKey the {@code Idempotency-Key} header, a UUID: the stage's operation id
     * @param file the file part, or null when none (or an empty one) was sent
     */
    public Uploaded upload(CitizenCaller caller, UUID draftId, String idempotencyKey, List<String> field,
                           UploadedFile file) {
        requireEnabled();
        requireDraft(caller, draftId);
        UUID operation = operation(idempotencyKey);
        EvidenceField evidence = field(field);
        UploadedFile checked = checked(file);
        StageOwner owner = owner(caller, draftId);
        DraftAdmission admission;
        try {
            admission = staging.admitDraft(owner, evidence, operation, checked, () -> audit.record(
                entry(AuditAction.CITIZEN_DOCUMENT_UPLOADED, caller, draftId, evidence), List.of()));
        } catch (StagingLimitError limit) {
            throw new CitizenDocumentError(CitizenDocumentRefusal.of(limit.refusal()));
        } catch (StagingOperationReusedError reused) {
            throw new CitizenDocumentError(CitizenDocumentRefusal.OPERATION_REUSED);
        } catch (NotFoundError gone) {
            throw new NotFoundError(CitizenDraftService.NOT_FOUND);
        }
        if (admission.replayed() && !admission.live()) {
            // The key named a file that has since been removed: answering it as stored would be untrue.
            throw new CitizenDocumentError(CitizenDocumentRefusal.OPERATION_REUSED);
        }
        return new Uploaded(admission.file(), !admission.replayed());
    }

    /** The draft's live files, in upload order. */
    public List<DraftFile> list(CitizenCaller caller, UUID draftId) {
        requireEnabled();
        requireDraft(caller, draftId);
        return staging.draftFiles(owner(caller, draftId));
    }

    /**
     * Removes one of the draft's files. A file already removed is no error: the answer is the same.
     *
     * @throws NotFoundError when the draft is not the caller's live draft, or the file is not one of its files
     */
    public void remove(CitizenCaller caller, UUID draftId, String documentId) {
        requireEnabled();
        requireDraft(caller, draftId);
        try {
            UUID.fromString(documentId);
        } catch (IllegalArgumentException notAnId) {
            throw new NotFoundError(DOCUMENT_NOT_FOUND);
        }
        StageOwner owner = owner(caller, draftId);
        try {
            staging.removeDraftFile(owner, documentId, field -> audit.record(
                entry(AuditAction.CITIZEN_DOCUMENT_REMOVED, caller, draftId, field), List.of()));
        } catch (NotFoundError gone) {
            throw new NotFoundError(DOCUMENT_NOT_FOUND);
        }
    }

    private void requireEnabled() {
        if (!policy.enabled()) {
            throw new CitizenDocumentError(CitizenDocumentRefusal.DOCUMENT_UPLOAD_UNAVAILABLE);
        }
    }

    private void requireDraft(CitizenCaller caller, UUID draftId) {
        if (drafts.find(draftId, caller.uid()).isEmpty()) {
            throw new NotFoundError(CitizenDraftService.NOT_FOUND);
        }
    }

    private static StageOwner owner(CitizenCaller caller, UUID draftId) {
        return new StageOwner(StageOwner.Kind.DRAFT, draftId.toString(), caller.uid());
    }

    private static AuditEntry entry(AuditAction action, CitizenCaller caller, UUID draftId, EvidenceField field) {
        return AuditEntry.of(action, AuditActor.citizen(caller.uid()), CitizenDraftService.AUDIT_ENTITY,
            draftId.toString(), null).withFields(List.of(field.wireName()));
    }

    static UUID operation(String idempotencyKey) {
        if (idempotencyKey != null) {
            String sent = idempotencyKey.trim();
            try {
                UUID key = UUID.fromString(sent);
                // UUID.fromString accepts short groups ("1-1-1-1-1"); only the canonical form names an operation.
                if (key.toString().equalsIgnoreCase(sent)) {
                    return key;
                }
            } catch (IllegalArgumentException notAKey) {
                // Answered below, in the same words as a missing key.
            }
        }
        throw new InvalidInputError("Invalid request",
            List.of(new FieldError("Idempotency-Key", "Idempotency-Key is required and must be a UUID")));
    }

    static EvidenceField field(List<String> values) {
        if (values != null && values.size() == 1) {
            var known = EvidenceField.of(values.getFirst());
            if (known.isPresent()) {
                return known.get();
            }
        }
        throw new InvalidInputError("Invalid upload",
            List.of(new FieldError("field", "field must name one of the application's upload questions")));
    }

    /** Decision 3's checks, before anything is stored, each a fixed code. */
    static UploadedFile checked(UploadedFile file) {
        if (file == null || file.content() == null || file.content().length == 0) {
            throw new CitizenDocumentError(CitizenDocumentRefusal.DOCUMENT_EMPTY);
        }
        if (!UploadPolicy.isAllowedUploadType(file.mimeType())) {
            throw new CitizenDocumentError(CitizenDocumentRefusal.DOCUMENT_TYPE);
        }
        if (file.content().length > StagingPolicy.DRAFT_FILE_MAX_BYTES) {
            throw new CitizenDocumentError(CitizenDocumentRefusal.DOCUMENT_TOO_LARGE);
        }
        UploadedFile named = UploadedFile.of(file.content(), name(file.originalName()), file.mimeType());
        try {
            UploadContentPolicy.verify(named);
        } catch (InvalidInputError refused) {
            throw new CitizenDocumentError(CitizenDocumentRefusal.DOCUMENT_CONTENT);
        }
        return named;
    }

    /**
     * The name to store: the last path segment of what the browser sent, without control characters, at most
     * {@link #MAX_NAME_LENGTH} characters, or {@link #UNNAMED}. A name is shown back to the citizen and to staff, so
     * a name that cannot be stored is made storable rather than refused: the same name always gives the same result,
     * so a replay still matches.
     */
    static String name(String sent) {
        if (sent == null) {
            return UNNAMED;
        }
        String last = sent.substring(Math.max(sent.lastIndexOf('/'), sent.lastIndexOf('\\')) + 1);
        StringBuilder kept = new StringBuilder();
        last.codePoints().filter(c -> !Character.isISOControl(c)).forEach(kept::appendCodePoint);
        String name = kept.toString().strip();
        if (name.length() > MAX_NAME_LENGTH) {
            // Never cut a surrogate pair in half: the stored name would not be valid text.
            int end = Character.isHighSurrogate(name.charAt(MAX_NAME_LENGTH - 1)) ? MAX_NAME_LENGTH - 1
                : MAX_NAME_LENGTH;
            name = name.substring(0, end).strip();
        }
        return name.isEmpty() ? UNNAMED : name;
    }
}
