package uk.gov.hmcts.reform.deedpoll.domain.staging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.UpstreamFailureError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftService;
import uk.gov.hmcts.reform.deedpoll.domain.documents.DocumentDownload;
import uk.gov.hmcts.reform.deedpoll.domain.documents.DocumentUpload;
import uk.gov.hmcts.reform.deedpoll.domain.documents.DocumentUploadAudit;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadedFile;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DocumentDirection;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DocumentStorageState;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollSupportingDocumentRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollSupportingDocumentTypeRepository;
import uk.gov.hmcts.reform.deedpoll.storage.CdamDocumentUploads;
import uk.gov.hmcts.reform.deedpoll.storage.CorrespondenceDocumentReader;
import uk.gov.hmcts.reform.deedpoll.storage.DocumentStorageRule;
import uk.gov.hmcts.reform.deedpoll.storage.StagedPayloads;

import java.io.IOException;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

/** Internal seam: adapters must authenticate owner and authorise its target case before calling. */
@Slf4j
@Service
public class OwnedStaging {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final StagingPolicy policy;
    private final StagedPayloads payloads;
    private final DeedPollRepository cases;
    private final DeedPollSupportingDocumentRepository documents;
    private final DeedPollSupportingDocumentTypeRepository types;
    private final Optional<CdamDocumentUploads> uploads;
    private final CorrespondenceDocumentReader reader;
    private final DocumentUploadAudit uploadAudit;
    private final Clock clock;

    @Autowired
    public OwnedStaging(JdbcTemplate jdbc, PlatformTransactionManager transactions, StagingPolicy policy,
                        StagedPayloads payloads, DeedPollRepository cases,
                        DeedPollSupportingDocumentRepository documents,
                        DeedPollSupportingDocumentTypeRepository types, Optional<CdamDocumentUploads> uploads,
                        CorrespondenceDocumentReader reader, DocumentUploadAudit uploadAudit) {
        this(jdbc, transactions, policy, payloads, cases, documents, types, uploads, reader, uploadAudit,
            Clock.systemUTC());
    }

    public OwnedStaging(JdbcTemplate jdbc, PlatformTransactionManager transactions, StagingPolicy policy,
                        StagedPayloads payloads, DeedPollRepository cases,
                        DeedPollSupportingDocumentRepository documents,
                        DeedPollSupportingDocumentTypeRepository types, Optional<CdamDocumentUploads> uploads,
                        CorrespondenceDocumentReader reader, DocumentUploadAudit uploadAudit,
                        Clock clock) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
        this.policy = policy;
        this.payloads = payloads;
        this.cases = cases;
        this.documents = documents;
        this.types = types;
        this.uploads = uploads;
        this.reader = reader;
        this.uploadAudit = uploadAudit;
        this.clock = clock;
        if (policy.enabled() && uploads.isEmpty()) {
            throw new IllegalArgumentException("Owned staging requires CDAM storage");
        }
    }

    public record Receipt(String id, Instant expiresOn, String state) { }

    private record Stage(String id, String originalName, String mimeType, int size, String checksum,
                         Instant expiry, String state, String caseId, String documentId, String typeId,
                         String field) {
        Receipt receipt() {
            return new Receipt(id, expiry, state);
        }

        @Override
        public String toString() {
            return "Stage[redacted]";
        }
    }

    /** A record owner's admission; a draft's must name its field. */
    public Receipt admit(StageOwner owner, UUID operation, UploadedFile submitted) {
        return admit(owner, null, operation, submitted);
    }

    /**
     * Admits one file. A draft owner names the upload page it came from ({@code field}), and is held to its field,
     * draft, citizen and all-citizen limits under the quota lock, each refused with its own
     * {@link StagingLimitError}; its stage expires with the draft's own lifetime cap, never later. A record owner
     * names no field and keeps the shared limits.
     */
    public Receipt admit(StageOwner owner, EvidenceField field, UUID operation, UploadedFile submitted) {
        return admitStage(owner, field, operation, submitted, () -> { }).stage().receipt();
    }

    /**
     * A draft's live file as its owner may see it: never its checksum, operation, expiry, subject or state.
     */
    public record DraftFile(String id, EvidenceField field, String originalName, String mimeType, int size) {
        @Override
        public String toString() {
            return "DraftFile[" + id + "]";
        }
    }

    /**
     * What a draft admission did: the file, whether this was a replay of the same operation, and whether the file a
     * replay names is still live (a replay of a file since removed is not).
     */
    public record DraftAdmission(DraftFile file, boolean replayed, boolean live) { }

    /**
     * A citizen adapter's admission (plan 20261214-citizen-5a, decision 1): {@link #admit}'s rules, answering the
     * file and whether it was a replay. {@code whenAdmitted} runs inside the admission's own transaction, only when a
     * new stage was written, so its audit event commits or rolls back with the stage.
     *
     * @throws StagingOperationReusedError when {@code operation} already names a different file on this draft
     */
    public DraftAdmission admitDraft(StageOwner owner, EvidenceField field, UUID operation, UploadedFile submitted,
                                     Runnable whenAdmitted) {
        Objects.requireNonNull(field);
        Admission admission = admitStage(owner, field, operation, submitted, whenAdmitted);
        Stage stage = admission.stage();
        return new DraftAdmission(new DraftFile(stage.id(), field, stage.originalName(), stage.mimeType(),
            stage.size()), admission.replayed(), stage.state().equals("Staged"));
    }

    private record Admission(Stage stage, boolean replayed) { }

    private Admission admitStage(StageOwner owner, EvidenceField field, UUID operation, UploadedFile submitted,
                                 Runnable whenAdmitted) {
        outsideTransaction();
        Objects.requireNonNull(operation);
        if ((owner.kind() == StageOwner.Kind.DRAFT) != (field != null)) {
            throw new IllegalArgumentException("A draft stage names its field, and only a draft stage does");
        }
        policy.validate(owner, submitted);
        UploadedFile file = UploadedFile.of(submitted.content().clone(),
            submitted.originalName(), submitted.mimeType());
        String fieldName = field == null ? null : field.wireName();
        return transaction.execute(status -> {
            // Lock order everywhere: case or draft (when present), quota, then stage.
            Instant draftCap = null;
            if (owner.kind() == StageOwner.Kind.RECORD) {
                cases.lockUnfencedForDeedPreparation(owner.id()).orElseThrow(OwnedStaging::missing);
            } else {
                draftCap = lockDraft(owner);
            }
            payloads.lockQuota();
            List<String> existing = jdbc.query("""
                SELECT id FROM deedpoll_ownedstage WHERE "ownerKind" = ? AND "ownerId" = ? AND "operationId" = ?
                """, (row, index) -> row.getString(1), owner.kind().name(), owner.id(), operation);
            if (!existing.isEmpty()) {
                Stage stage = lock(owner, existing.getFirst());
                if (!stage.originalName().equals(file.originalName()) || !stage.mimeType().equals(file.mimeType())
                    || stage.size() != file.size() || !Objects.equals(stage.field(), fieldName)
                    || !stage.checksum().equals(StagedPayloads.checksum(file.content()))) {
                    throw new StagingOperationReusedError();
                }
                return new Admission(stage, true);
            }
            if (owner.kind() == StageOwner.Kind.DRAFT) {
                checkDraftLimits(owner, fieldName, file.size());
            } else {
                long[] used = jdbc.queryForObject("""
                    SELECT count(*), coalesce(sum(s."sizeBytes"), 0) FROM deedpoll_ownedstage s
                    JOIN deedpoll_stagedpayload p ON p.id = s.id WHERE s."ownerKind" = ? AND s."ownerId" = ?
                    """, (row, index) -> new long[]{row.getLong(1), row.getLong(2)},
                    owner.kind().name(), owner.id());
                if (used[0] >= policy.maxFiles(owner) || file.size() > policy.maxBytes(owner)
                    || used[1] > policy.maxBytes(owner) - file.size()) {
                    throw new ConflictError("The owner's staging capacity has been reached");
                }
            }
            String id = UUID.randomUUID().toString();
            String checksum = payloads.retain(id, file.content(), owner.kind() == StageOwner.Kind.DRAFT
                ? StagedPayloads.Pool.CITIZEN : StagedPayloads.Pool.SHARED);
            Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
            Instant expiry = draftCap != null ? draftCap : now.plus(policy.recordExpiry());
            if (!expiry.isAfter(now)) {
                throw missing();
            }
            jdbc.update("""
                INSERT INTO deedpoll_ownedstage
                    (id, "ownerKind", "ownerId", subject, "operationId", "originalName", "mimeType", "sizeBytes",
                     checksum, "createdOn", "expiresOn", state, field)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'Staged', ?)
                """, id, owner.kind().name(), owner.id(), owner.subject(), operation,
                file.originalName(), file.mimeType(),
                file.size(), checksum, Timestamp.from(now), Timestamp.from(expiry), fieldName);
            whenAdmitted.run();
            return new Admission(new Stage(id, file.originalName(), file.mimeType(), file.size(), checksum, expiry,
                "Staged", null, null, null, fieldName), false);
        });
    }

    /**
     * A draft's live ({@code Staged}) files in upload order. The caller has already established that the draft is
     * the owner's own live one; this reads only stages bound to that owner and subject.
     */
    public List<DraftFile> draftFiles(StageOwner owner) {
        policy.requireEnabled();
        if (owner.kind() != StageOwner.Kind.DRAFT) {
            throw new IllegalArgumentException("Only a draft lists its files");
        }
        return jdbc.query("""
            SELECT id, field, "originalName", "mimeType", "sizeBytes" FROM deedpoll_ownedstage
             WHERE "ownerKind" = 'DRAFT' AND "ownerId" = ? AND subject = ? AND state = 'Staged'
             ORDER BY "createdOn", id
            """, (row, index) -> new DraftFile(row.getString("id"),
                EvidenceField.of(row.getString("field")).orElseThrow(), row.getString("originalName"),
                row.getString("mimeType"), row.getInt("sizeBytes")), owner.id(), owner.subject());
    }

    /**
     * Removes one of a live draft's files, locking the draft first ({@code FOR SHARE}, admission's order), so a
     * submit or a delete of the draft cannot interleave. A file already removed is answered {@code false} and nothing
     * changes; {@code whenRemoved} runs inside the removal's transaction, given the file's field, only when a file was
     * removed.
     *
     * @throws NotFoundError when the draft is not the owner's live draft, or the file is not one of its stages
     */
    public boolean removeDraftFile(StageOwner owner, String id, Consumer<EvidenceField> whenRemoved) {
        outsideTransaction();
        if (owner.kind() != StageOwner.Kind.DRAFT) {
            throw new IllegalArgumentException("Only a draft removes its files this way");
        }
        Boolean removed = transaction.execute(status -> {
            lockDraft(owner);
            Stage stage = lock(owner, id);
            if (stage.state().equals("Removed") || stage.state().equals("Expired")) {
                return false;
            }
            if (!stage.state().equals("Staged")) {
                throw conflict();
            }
            discard(id, "Removed");
            whenRemoved.accept(EvidenceField.of(stage.field()).orElseThrow());
            return true;
        });
        return Boolean.TRUE.equals(removed);
    }

    /**
     * Locks the owner's own live, unsubmitted draft {@code FOR SHARE}, so a delete or a submit (each {@code FOR
     * UPDATE}) waits for this admission and then sees its stage. Answers the draft's lifetime cap, its creation plus
     * {@link CitizenDraftService#MAX_LIFETIME_DAYS} days: the latest any save can move its expiry to.
     */
    private Instant lockDraft(StageOwner owner) {
        UUID draft;
        try {
            draft = UUID.fromString(owner.id());
        } catch (IllegalArgumentException notADraftId) {
            throw missing();
        }
        List<Timestamp> cap = jdbc.query("""
            SELECT created_at + make_interval(days => ?) FROM deedpoll_citizen_application
             WHERE id = ? AND owner_uid = ? AND expires_at > now() AND submitted_at IS NULL FOR SHARE
            """, (row, index) -> row.getTimestamp(1), CitizenDraftService.MAX_LIFETIME_DAYS, draft,
            owner.subject());
        if (cap.isEmpty()) {
            throw missing();
        }
        return cap.getFirst().toInstant().truncatedTo(ChronoUnit.MILLIS);
    }

    /** Decision 4's limits, in a fixed order, read under the quota lock so racing admissions cannot pass them. */
    private void checkDraftLimits(StageOwner owner, String field, int size) {
        long[] draft = jdbc.queryForObject("""
            SELECT count(*) FILTER (WHERE s.field = ?), count(*), coalesce(sum(s."sizeBytes"), 0)
              FROM deedpoll_ownedstage s JOIN deedpoll_stagedpayload p ON p.id = s.id
             WHERE s."ownerKind" = 'DRAFT' AND s."ownerId" = ?
            """, (row, index) -> new long[]{row.getLong(1), row.getLong(2), row.getLong(3)}, field, owner.id());
        if (draft[0] >= StagingPolicy.DRAFT_FIELD_MAX_FILES) {
            throw new StagingLimitError(StagingRefusal.DOCUMENT_LIMIT_FIELD);
        }
        if (draft[1] >= StagingPolicy.DRAFT_MAX_FILES || draft[2] > policy.draftMaxBytes() - size) {
            throw new StagingLimitError(StagingRefusal.DOCUMENT_LIMIT_DRAFT);
        }
        long citizen = jdbc.queryForObject("""
            SELECT coalesce(sum(s."sizeBytes"), 0) FROM deedpoll_ownedstage s
              JOIN deedpoll_stagedpayload p ON p.id = s.id WHERE s."ownerKind" = 'DRAFT' AND s.subject = ?
            """, Long.class, owner.subject());
        if (citizen > policy.citizenMaxBytes() - size) {
            throw new StagingLimitError(StagingRefusal.DOCUMENT_LIMIT_CITIZEN);
        }
        if (payloads.used(StagedPayloads.Pool.CITIZEN) > policy.draftMaxTotalBytes() - size) {
            throw new StagingLimitError(StagingRefusal.DOCUMENT_CAPACITY);
        }
    }

    /** A durable draft-to-case assertion must come from the owning application, never an upload request. */
    public String promote(StageOwner owner, String stageId, String caseId, String typeId) {
        outsideTransaction();
        if (owner.kind() == StageOwner.Kind.RECORD && !owner.id().equals(caseId)) {
            throw missing();
        }
        Stage stage = transaction.execute(status -> reserve(owner, stageId, caseId, typeId));
        if (stage.state().equals("Consumed")) {
            return stage.documentId();
        }
        List<byte[]> retained = jdbc.query("SELECT content FROM deedpoll_stagedpayload WHERE id = ?",
            (row, index) -> row.getBytes(1), stage.id());
        if (retained.isEmpty()) {
            // Another replica may have completed read-back between reservation and this read.
            Stage current = transaction.execute(status -> lock(owner, stageId));
            if (current.state().equals("Consumed")) {
                return current.documentId();
            }
            throw conflict();
        }
        byte[] bytes = retained.getFirst();
        DocumentUpload upload = DocumentUpload.of(caseId, typeId,
            UploadedFile.of(bytes, stage.originalName(), stage.mimeType()), Optional.empty(),
            Optional.of(DocumentDirection.Incoming));
        uploads.orElseThrow().continuePrepared(caseId, stage.documentId(), upload);
        verifyAndConsume(owner, stage);
        return stage.documentId();
    }

    private Stage reserve(StageOwner owner, String id, String caseId, String typeId) {
        cases.lockUnfencedForDeedPreparation(caseId).orElseThrow(OwnedStaging::missing);
        Stage stage = lock(owner, id);
        if (!stage.state().equals("Staged")) {
            if ((stage.state().equals("Promoting") || stage.state().equals("Consumed"))
                && caseId.equals(stage.caseId()) && Objects.equals(typeId, stage.typeId())) {
                return stage;
            }
            throw conflict();
        }
        if (!clock.instant().isBefore(stage.expiry())) {
            throw conflict();
        }
        var parent = cases.findById(caseId).orElseThrow(OwnedStaging::missing);
        DocumentStorageRule.requireCaseReady(Optional.ofNullable(parent.getCcdCaseReference()));
        var type = types.findById(typeId).orElseThrow(OwnedStaging::missing);
        var document = DocumentUpload.of(caseId, typeId,
            UploadedFile.of(new byte[0], stage.originalName(), stage.mimeType()),
            Optional.empty(), Optional.of(DocumentDirection.Incoming))
            .newRow(parent, type);
        document.setSizeBytes(stage.size());
        document.setStorageState(DocumentStorageState.UploadPending);
        documents.saveAndFlush(document);
        // The promoting owner is the uploader; the event commits with the reservation, before any remote work.
        uploadAudit.uploaded(document, uploader(owner));
        jdbc.update("""
            UPDATE deedpoll_ownedstage SET state = 'Promoting', "caseId" = ?, "documentId" = ?,
                "documentTypeId" = ? WHERE id = ?
            """, caseId, document.getId(), typeId, id);
        return lock(owner, id);
    }

    /**
     * A draft's file was uploaded by its citizen, whose {@code uid} never goes in the name column.
     */
    private static AuditActor uploader(StageOwner owner) {
        return owner.kind() == StageOwner.Kind.DRAFT
            ? AuditActor.citizen(owner.subject())
            : new AuditActor(owner.subject(), owner.subject(), false);
    }

    /**
     * A queued citizen file as the attachment job sees it (plan 20261214-citizen-5a, decision 8): where its stage has
     * got to, and the case and document row it is bound to. Never its name, bytes or checksum in {@code toString}.
     */
    public record QueuedFile(String stageId, String state, String caseId, String documentId) { }

    /** What reading a promoted file back from the store found. */
    public enum ReadBack {
        /**
         * The stored bytes are the stage's: the stage is {@code Consumed} and its payload gone.
         */
        CONSUMED,
        /** The store answered with other bytes: the payload is kept. */
        MISMATCH,
        /** The store could not be read: nothing is decided, and the payload is kept. */
        UNREADABLE
    }

    /**
     * Reserves a submitted draft's queued file for promotion: under the case's lock, a {@code Queued} stage gets its
     * document row ({@code UploadPending}, nothing sent, the upload audited under the citizen) and moves to
     * {@code Promoting}, in one commit; a {@code Promoting} or {@code Consumed} stage is answered as it stands. The
     * case and type are the ones submit bound, never a caller's.
     *
     * @throws NotFoundError if its case is gone or fenced
     * @throws ConflictError if the stage is not a draft's, its document type is missing, the case is not linked to
     *     CCD yet, or the stage is in any other state
     */
    public QueuedFile reserveQueued(String stageId) {
        outsideTransaction();
        Stage stage = transaction.execute(status -> {
            // A queued row whose stage is no draft's is a fault, not a wait: a conflict, so the job asks a person.
            StageOwner owner = queuedOwnerOf(stageId);
            // Lock order everywhere: the case, then the stage. The bound case is read unlocked first; a bound case is
            // never rewritten (V66's trigger), so the stage locked afterwards names the same one.
            String caseId = jdbc.queryForObject("SELECT \"caseId\" FROM deedpoll_ownedstage WHERE id = ?",
                String.class, stageId);
            if (caseId == null) {
                throw conflict();
            }
            cases.lockUnfencedForDeedPreparation(caseId).orElseThrow(OwnedStaging::missing);
            Stage current = lock(owner, stageId);
            if (current.state().equals("Promoting") || current.state().equals("Consumed")) {
                return current;
            }
            if (!current.state().equals("Queued")) {
                throw conflict();
            }
            var parent = cases.findById(current.caseId()).orElseThrow(OwnedStaging::missing);
            DocumentStorageRule.requireCaseReady(Optional.ofNullable(parent.getCcdCaseReference()));
            // Nothing ties a stage to its type (V29 has no foreign key), so a missing one is a fault, never a wait.
            var type = types.findById(current.typeId()).orElseThrow(OwnedStaging::conflict);
            var document = DocumentUpload.of(current.caseId(), current.typeId(),
                    UploadedFile.of(new byte[0], current.originalName(), current.mimeType()),
                    Optional.empty(), Optional.of(DocumentDirection.Incoming))
                .newRow(parent, type);
            document.setSizeBytes(current.size());
            document.setStorageState(DocumentStorageState.UploadPending);
            documents.saveAndFlush(document);
            uploadAudit.uploaded(document, AuditActor.citizen(owner.subject()));
            jdbc.update("UPDATE deedpoll_ownedstage SET state = 'Promoting', \"documentId\" = ? WHERE id = ?",
                document.getId(), stageId);
            return lock(owner, stageId);
        });
        return new QueuedFile(stage.id(), stage.state(), stage.caseId(), stage.documentId());
    }

    /**
     * Sends a reserved file's retained bytes and attaches them, through the job's entry point, which never sends a
     * file twice from one claim and keeps an unsubmitted attach retryable. Throws whatever stopped it; the caller
     * decides by reading the document row.
     */
    public void uploadQueued(QueuedFile file) {
        outsideTransaction();
        StageOwner owner = transaction.execute(status -> draftOwnerOf(file.stageId()));
        Stage stage = transaction.execute(status -> lock(owner, file.stageId()));
        List<byte[]> retained = jdbc.query("SELECT content FROM deedpoll_stagedpayload WHERE id = ?",
            (row, index) -> row.getBytes(1), stage.id());
        if (retained.isEmpty() || !stage.state().equals("Promoting")) {
            throw conflict();
        }
        DocumentUpload upload = DocumentUpload.of(stage.caseId(), stage.typeId(),
            UploadedFile.of(retained.getFirst(), stage.originalName(), stage.mimeType()), Optional.empty(),
            Optional.of(DocumentDirection.Incoming));
        uploads.orElseThrow().uploadQueued(stage.caseId(), stage.documentId(), upload);
    }

    /**
     * Reads a promoted file back from the store and, only when the bytes are the stage's own and the row is
     * {@code Attached}, consumes the stage. A mismatch or an unreadable store keeps the payload.
     */
    public ReadBack readBackQueued(QueuedFile file) {
        outsideTransaction();
        StageOwner owner = transaction.execute(status -> draftOwnerOf(file.stageId()));
        Stage stage = transaction.execute(status -> lock(owner, file.stageId()));
        if (stage.state().equals("Consumed")) {
            return ReadBack.CONSUMED;
        }
        DocumentDownload download;
        byte[] bytes;
        try {
            download = reader.downloadDocument(stage.caseId(), stage.documentId());
            try (var stream = download.stream()) {
                bytes = stream.readNBytes(stage.size() + 1);
            }
        } catch (IOException | RuntimeException unreadable) {
            return ReadBack.UNREADABLE;
        }
        if (bytes.length != stage.size() || !StagedPayloads.checksum(bytes).equals(stage.checksum())) {
            return ReadBack.MISMATCH;
        }
        consume(owner, stage, download);
        return ReadBack.CONSUMED;
    }

    /** The draft owner a stage was admitted under, read from the stage itself: the job holds no request. */
    private StageOwner draftOwnerOf(String stageId) {
        List<StageOwner> found = jdbc.query("""
            SELECT "ownerId", subject FROM deedpoll_ownedstage WHERE id = ? AND "ownerKind" = 'DRAFT'
            """, (row, index) -> new StageOwner(StageOwner.Kind.DRAFT, row.getString(1), row.getString(2)), stageId);
        if (found.isEmpty()) {
            throw missing();
        }
        return found.getFirst();
    }

    private StageOwner queuedOwnerOf(String stageId) {
        try {
            return draftOwnerOf(stageId);
        } catch (NotFoundError notADraftsStage) {
            throw conflict();
        }
    }

    private void verifyAndConsume(StageOwner owner, Stage stage) {
        var download = reader.downloadDocument(stage.caseId(), stage.documentId());
        try (var stream = download.stream()) {
            byte[] bytes = stream.readNBytes(stage.size() + 1);
            if (bytes.length != stage.size() || !StagedPayloads.checksum(bytes).equals(stage.checksum())) {
                throw new UpstreamFailureError("Stored upload verification failed; staging bytes were kept");
            }
        } catch (IOException failure) {
            throw new UpstreamFailureError("Stored upload verification failed; staging bytes were kept");
        }
        consume(owner, stage, download);
    }

    private void consume(StageOwner owner, Stage stage, DocumentDownload download) {
        transaction.executeWithoutResult(status -> {
            Stage current = lock(owner, stage.id());
            var document = documents.findUnfencedByIdAndDeedPollIdForUpdate(stage.documentId(), stage.caseId())
                .orElseThrow(OwnedStaging::missing);
            if (document.getStorageState() != DocumentStorageState.Attached
                || !Objects.equals(document.getCdamDocumentId(), download.document().getCdamDocumentId())) {
                throw conflict();
            }
            if (current.state().equals("Promoting")) {
                jdbc.update("UPDATE deedpoll_ownedstage SET state = 'Consumed' WHERE id = ?", stage.id());
                jdbc.update("DELETE FROM deedpoll_stagedpayload WHERE id = ?", stage.id());
            }
        });
    }

    public void remove(StageOwner owner, String id) {
        outsideTransaction();
        transaction.executeWithoutResult(status -> {
            Stage stage = lock(owner, id);
            if (stage.state().equals("Removed") || stage.state().equals("Expired")) {
                return;
            }
            if (!stage.state().equals("Staged")) {
                throw conflict();
            }
            discard(id, "Removed");
        });
    }

    /** Lock both stage and payload with SKIP LOCKED so a contended payload cannot starve later rows. */
    public int expire() {
        outsideTransaction();
        long started = System.nanoTime();
        long bytes = 0;
        int rows = 0;
        while (rows < policy.cleanupRows() && System.nanoTime() - started < policy.cleanupTime().toNanos()) {
            long budget = policy.cleanupBytes() - bytes;
            long remainingMs = Math.max(1,
                (policy.cleanupTime().toNanos() - (System.nanoTime() - started)) / 1000000);
            Integer removed;
            try {
                removed = transaction.execute(status -> {
                    jdbc.queryForObject("SELECT set_config('statement_timeout', ?, true)",
                        String.class, remainingMs + "ms");
                    jdbc.execute("SET LOCAL lock_timeout = '100ms'");
                    List<String> ids = jdbc.query("""
                        SELECT s.id FROM deedpoll_ownedstage s JOIN deedpoll_stagedpayload p ON p.id = s.id
                        WHERE s.state = 'Staged' AND s."expiresOn" <= ? AND s."sizeBytes" <= ?
                        ORDER BY s."expiresOn", s.id LIMIT 1 FOR UPDATE OF s, p SKIP LOCKED
                        """, (row, index) -> row.getString(1), Timestamp.from(clock.instant()), budget);
                    if (ids.isEmpty()) {
                        return null;
                    }
                    int size = jdbc.queryForObject("SELECT \"sizeBytes\" FROM deedpoll_ownedstage WHERE id = ?",
                        Integer.class, ids.getFirst());
                    discard(ids.getFirst(), "Expired");
                    return size;
                });
            } catch (DataAccessException budgetReached) {
                if (!cleanupTimeout(budgetReached)) {
                    throw budgetReached;
                }
                log.warn("Staging expiry stopped after {} rows and {} bytes: {}",
                    rows, bytes, budgetReached.getClass().getSimpleName());
                break;
            }
            if (removed == null) {
                break;
            }
            bytes += removed;
            rows++;
        }
        return rows;
    }

    private static boolean cleanupTimeout(DataAccessException failure) {
        // PostgreSQL lock_timeout can remain untranslated by Spring's JDBC exception translator.
        return failure instanceof QueryTimeoutException || failure instanceof CannotAcquireLockException
            || failure.getMostSpecificCause() instanceof SQLException sql
                && ("55P03".equals(sql.getSQLState()) || "57014".equals(sql.getSQLState()));
    }

    private void discard(String id, String state) {
        jdbc.update("UPDATE deedpoll_ownedstage SET state = ? WHERE id = ?", state, id);
        jdbc.update("DELETE FROM deedpoll_stagedpayload WHERE id = ?", id);
    }

    private Stage lock(StageOwner owner, String id) {
        List<Stage> found = jdbc.query("""
            SELECT * FROM deedpoll_ownedstage WHERE id = ? AND "ownerKind" = ? AND "ownerId" = ?
                AND subject = ? FOR UPDATE
            """, (row, index) -> new Stage(row.getString("id"),
                row.getString("originalName"), row.getString("mimeType"),
                row.getInt("sizeBytes"), row.getString("checksum"), row.getTimestamp("expiresOn").toInstant(),
                row.getString("state"), row.getString("caseId"), row.getString("documentId"),
                row.getString("documentTypeId"), row.getString("field")),
            id, owner.kind().name(), owner.id(), owner.subject());
        if (found.isEmpty()) {
            throw missing();
        }
        return found.getFirst();
    }

    private void outsideTransaction() {
        policy.requireEnabled();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Staging requires committed steps outside any caller transaction");
        }
    }

    private static ConflictError conflict() {
        return new ConflictError("The stage cannot be changed or promoted; retained evidence must be reviewed");
    }

    private static NotFoundError missing() {
        return new NotFoundError("Owned stage or target not found");
    }
}
