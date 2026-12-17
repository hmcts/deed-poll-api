package uk.gov.hmcts.reform.deedpoll.domain.staging;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollPatch;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollService;
import uk.gov.hmcts.reform.deedpoll.domain.documents.DocumentUploadAudit;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadedFile;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollSupportingDocumentRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollSupportingDocumentTypeRepository;
import uk.gov.hmcts.reform.deedpoll.storage.CdamDocumentUploads;
import uk.gov.hmcts.reform.deedpoll.storage.CorrespondenceDocumentReader;
import uk.gov.hmcts.reform.deedpoll.storage.StagedPayloads;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * A citizen's draft stages (plan 20261214-citizen-5a, Task 1): their limits, their expiry and V66's schema, widened by
 * V67 to the minor's consent letter (plan 20261214-citizen-minor-journey, Task 1).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = "deedpoll.documents.staging.max-total-bytes=10485760")
class DraftStagingTest extends AbstractPostgresContainerTest {
    private static final EvidenceField SUPPORTING = EvidenceField.SUPPORTING_DOCUMENTS;
    private static final EvidenceField CONSENT = EvidenceField.CONSENT_LETTER;
    private static final EvidenceField MINOR = EvidenceField.MINOR_CONSENT_LETTER;
    private static final EvidenceField COURT = EvidenceField.COURT_CONSIDERATION;
    private static final int SIZE = 3;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private DeedPollRepository cases;
    @Autowired
    private DeedPollSupportingDocumentRepository documents;
    @Autowired
    private DeedPollSupportingDocumentTypeRepository types;
    @Autowired
    private DeedPollService caseService;
    @Autowired
    private DocumentUploadAudit uploadAudit;
    private final List<String> stages = new ArrayList<>();
    private final List<UUID> drafts = new ArrayList<>();
    private final List<String> createdCases = new ArrayList<>();
    private final List<String> preparations = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String id : stages) {
            jdbc.update("DELETE FROM deedpoll_citizen_evidence WHERE stage_id = ?", id);
            jdbc.update("DELETE FROM deedpoll_stagedpayload WHERE id = ?", id);
            jdbc.update("DELETE FROM deedpoll_ownedstage WHERE id = ?", id);
        }
        preparations.forEach(id -> jdbc.update("DELETE FROM deedpoll_stagedpayload WHERE id = ?", id));
        drafts.forEach(id -> jdbc.update("DELETE FROM deedpoll_citizen_application WHERE id = ?", id));
        createdCases.forEach(cases::deleteById);
    }

    @Test
    void eachFieldHoldsTenFilesAndTheOtherFieldIsCountedApart() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        var draft = draft("citizen-field");
        for (int i = 0; i < StagingPolicy.DRAFT_FIELD_MAX_FILES; i++) {
            admit(staging, draft, SUPPORTING);
        }
        assertRefused(() -> admit(staging, draft, SUPPORTING), StagingRefusal.DOCUMENT_LIMIT_FIELD);
        for (int i = 0; i < StagingPolicy.DRAFT_FIELD_MAX_FILES; i++) {
            admit(staging, draft, CONSENT);
        }
        assertRefused(() -> admit(staging, draft, CONSENT), StagingRefusal.DOCUMENT_LIMIT_FIELD);
        assertThat(liveFiles(draft)).isEqualTo(StagingPolicy.DRAFT_MAX_FILES);
    }

    @Test
    void courtConsiderationFilesCountTowardTheDraftsLimits() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        var draft = draft("citizen-court-files");
        for (int i = 0; i < StagingPolicy.DRAFT_FIELD_MAX_FILES; i++) {
            admit(staging, draft, COURT);
        }
        assertRefused(() -> admit(staging, draft, COURT), StagingRefusal.DOCUMENT_LIMIT_FIELD);
        for (int i = 0; i < StagingPolicy.DRAFT_FIELD_MAX_FILES; i++) {
            admit(staging, draft, SUPPORTING);
        }
        // Twenty live files across two fields: the draft is full, whichever field the next one is for.
        assertThat(liveFiles(draft)).isEqualTo(StagingPolicy.DRAFT_MAX_FILES);
        assertRefused(() -> admit(staging, draft, MINOR), StagingRefusal.DOCUMENT_LIMIT_DRAFT);

        var bytes = staging(policy(2 * SIZE, 1000, 1000), 1000);
        var small = draft("citizen-court-bytes");
        admit(bytes, small, COURT);
        admit(bytes, small, SUPPORTING);
        assertRefused(() -> admit(bytes, small, CONSENT), StagingRefusal.DOCUMENT_LIMIT_DRAFT);
    }

    @Test
    void removedFileGivesItsPlaceBack() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        var draft = draft("citizen-removed");
        OwnedStaging.Receipt first = null;
        for (int i = 0; i < StagingPolicy.DRAFT_FIELD_MAX_FILES; i++) {
            var receipt = admit(staging, draft, SUPPORTING);
            first = first == null ? receipt : first;
        }
        staging.remove(draft, first.id());
        admit(staging, draft, SUPPORTING);
        assertRefused(() -> admit(staging, draft, SUPPORTING), StagingRefusal.DOCUMENT_LIMIT_FIELD);
    }

    @Test
    void theDraftByteLimitAtItsEdgeAndOneOver() {
        var staging = staging(policy(3 * SIZE, 1000, 1000), 1000);
        var draft = draft("citizen-draft-bytes");
        for (int i = 0; i < 3; i++) {
            admit(staging, draft, i == 0 ? CONSENT : SUPPORTING);
        }
        assertRefused(() -> admit(staging, draft, SUPPORTING), StagingRefusal.DOCUMENT_LIMIT_DRAFT);
        // Another draft of the same citizen has its own budget.
        admit(staging, draft("citizen-draft-bytes"), SUPPORTING);
    }

    @Test
    void theCitizenByteLimitCountsEveryDraftOfTheirsAndNobodyElses() {
        var staging = staging(policy(1000, 3 * SIZE, 1000), 1000);
        var first = draft("citizen-total");
        var second = draft("citizen-total");
        admit(staging, first, SUPPORTING);
        admit(staging, first, SUPPORTING);
        admit(staging, second, SUPPORTING);
        assertRefused(() -> admit(staging, second, CONSENT), StagingRefusal.DOCUMENT_LIMIT_CITIZEN);
        assertRefused(() -> admit(staging, draft("citizen-total"), SUPPORTING),
            StagingRefusal.DOCUMENT_LIMIT_CITIZEN);
        admit(staging, draft("someone-else"), SUPPORTING);
    }

    @Test
    void theAllCitizenTotalAtItsEdgeAndOneOver() {
        long used = citizenUsed();
        var staging = staging(policy(1000, used + 2 * SIZE, used + 2 * SIZE), used + 2 * SIZE);
        admit(staging, draft("all-a"), SUPPORTING);
        admit(staging, draft("all-b"), SUPPORTING);
        assertRefused(() -> admit(staging, draft("all-c"), SUPPORTING), StagingRefusal.DOCUMENT_CAPACITY);
    }

    @Test
    void twoConcurrentUploadsThatTogetherPassALimitAdmitOne() throws Exception {
        var staging = staging(policy(1000, 2 * SIZE, 1000), 1000);
        var first = draft("citizen-race");
        var second = draft("citizen-race");
        admit(staging, first, SUPPORTING);
        var results = race(() -> admit(staging, first, SUPPORTING), () -> admit(staging, second, CONSENT));
        assertThat(results.stream().filter(OwnedStaging.Receipt.class::isInstance)).hasSize(1);
        assertThat(results.stream().filter(StagingLimitError.class::isInstance).map(StagingLimitError.class::cast)
            .map(StagingLimitError::refusal)).containsExactly(StagingRefusal.DOCUMENT_LIMIT_CITIZEN);
        assertThat(citizenBytes("citizen-race")).isEqualTo(2L * SIZE);
    }

    @Test
    void deedIsStillPreparedWhenEveryCitizenByteIsTaken() {
        long citizen = citizenUsed();
        var staging = staging(policy(1000, citizen + SIZE, citizen + SIZE), citizen + SIZE);
        admit(staging, draft("full"), SUPPORTING);
        assertRefused(() -> admit(staging, draft("full-2"), SUPPORTING), StagingRefusal.DOCUMENT_CAPACITY);
        long shared = new TransactionTemplate(transactions).execute(status ->
            new StagedPayloads(jdbc, 1).used(StagedPayloads.Pool.SHARED));
        // A shared capacity with room for exactly this deed: the citizens' bytes do not count against it.
        var payloads = new StagedPayloads(jdbc, shared + SIZE, citizen + SIZE);
        String preparation = UUID.randomUUID().toString();
        preparations.add(preparation);
        new TransactionTemplate(transactions).executeWithoutResult(status ->
            payloads.retain(preparation, new byte[SIZE]));
        String another = UUID.randomUUID().toString();
        preparations.add(another);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(status ->
            payloads.retain(another, new byte[SIZE]))).isInstanceOf(ConflictError.class);
    }

    @Test
    void draftStageExpiresWithItsDraftsLifetimeCapFixedAtAdmission() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        Instant created = Instant.now().minus(Duration.ofDays(10)).truncatedTo(ChronoUnit.MILLIS);
        var draft = draft("citizen-expiry", created);
        UUID operation = UUID.randomUUID();
        var receipt = track(staging.admit(draft, SUPPORTING, operation, file()));
        Instant cap = created.plus(Duration.ofDays(90));
        assertThat(receipt.expiresOn()).isEqualTo(cap);
        assertThat(jdbc.queryForObject("SELECT \"expiresOn\" FROM deedpoll_ownedstage WHERE id = ?",
            Timestamp.class, receipt.id()).toInstant()).isEqualTo(cap);
        // A save moves the draft's expiry; the stage's stays where admission fixed it, and a replay says so.
        jdbc.update("UPDATE deedpoll_citizen_application SET expires_at = now() + interval '30 days' WHERE id = ?",
            UUID.fromString(draft.id()));
        assertThat(staging.admit(draft, SUPPORTING, operation, file())).isEqualTo(receipt);
        assertThatThrownBy(() -> jdbc.update(
            "UPDATE deedpoll_ownedstage SET \"expiresOn\" = \"expiresOn\" + interval '1 day' WHERE id = ?",
            receipt.id())).isInstanceOf(DataAccessException.class);
    }

    @Test
    void onlyTheOwnersLiveUnsubmittedDraftAdmits() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        var draft = draft("citizen-own");
        assertThatThrownBy(() -> admit(staging, new StageOwner(StageOwner.Kind.DRAFT, draft.id(), "another"),
            SUPPORTING)).isInstanceOf(NotFoundError.class);
        assertThatThrownBy(() -> admit(staging, new StageOwner(StageOwner.Kind.DRAFT, "not-a-uuid", "citizen-own"),
            SUPPORTING)).isInstanceOf(NotFoundError.class);
        var expired = draft("citizen-own");
        jdbc.update("UPDATE deedpoll_citizen_application SET expires_at = now() - interval '1 second' WHERE id = ?",
            UUID.fromString(expired.id()));
        assertThatThrownBy(() -> admit(staging, expired, SUPPORTING)).isInstanceOf(NotFoundError.class);
        var submitted = draft("citizen-own");
        jdbc.update("UPDATE deedpoll_citizen_application SET submitted_at = now() WHERE id = ?",
            UUID.fromString(submitted.id()));
        assertThatThrownBy(() -> admit(staging, submitted, SUPPORTING)).isInstanceOf(NotFoundError.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_ownedstage WHERE subject = 'citizen-own'",
            Long.class)).isZero();
    }

    @Test
    void draftNamesItsFieldAndReplayMustNameTheSameOne() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        var draft = draft("citizen-fields");
        assertThatThrownBy(() -> staging.admit(draft, UUID.randomUUID(), file()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> staging.admit(new StageOwner(StageOwner.Kind.RECORD, "case", "staff"),
            SUPPORTING, UUID.randomUUID(), file())).isInstanceOf(IllegalArgumentException.class);
        UUID operation = UUID.randomUUID();
        var receipt = track(staging.admit(draft, SUPPORTING, operation, file()));
        assertThat(field(receipt.id())).isEqualTo("ajuploadsupporting_multiupload_1");
        assertThatThrownBy(() -> staging.admit(draft, CONSENT, operation, file())).isInstanceOf(ConflictError.class);
    }

    @Test
    void theTriggerAllowsExactlyTheNewMovesAndKeepsAQueuedStagesBinding() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        var draft = draft("citizen-trigger");
        var stage = admit(staging, draft, SUPPORTING);
        final String caseId = newCase();
        final String typeId = SUPPORTING.documentTypeId();
        // A Queued stage needs its case and type, and no document yet.
        assertRefusedUpdate("UPDATE deedpoll_ownedstage SET state = 'Queued' WHERE id = ?", stage.id());
        assertRefusedUpdate("""
            UPDATE deedpoll_ownedstage SET state = 'Queued', "caseId" = 'c', "documentTypeId" = 't',
                "documentId" = 'd' WHERE id = ?""", stage.id());
        assertRefusedUpdate("UPDATE deedpoll_ownedstage SET field = 'consentlettertolodgeonbehalfofanadult_"
            + "multiupload_1' WHERE id = ?", stage.id());
        queue(stage.id(), caseId, typeId);
        assertThat(state(stage.id())).isEqualTo("Queued");
        for (String rewrite : List.of(
            "UPDATE deedpoll_ownedstage SET \"caseId\" = 'another' WHERE id = ?",
            "UPDATE deedpoll_ownedstage SET \"documentTypeId\" = 'another' WHERE id = ?",
            "UPDATE deedpoll_ownedstage SET state = 'Expired', \"caseId\" = NULL, \"documentTypeId\" = NULL "
                + "WHERE id = ?",
            "UPDATE deedpoll_ownedstage SET state = 'Removed' WHERE id = ?",
            "UPDATE deedpoll_ownedstage SET state = 'Staged' WHERE id = ?",
            "UPDATE deedpoll_ownedstage SET state = 'Consumed', \"documentId\" = 'd' WHERE id = ?")) {
            assertRefusedUpdate(rewrite, stage.id());
        }
        String documentId = UUID.randomUUID().toString();
        jdbc.update("UPDATE deedpoll_ownedstage SET state = 'Promoting', \"documentId\" = ? WHERE id = ?",
            documentId, stage.id());
        assertRefusedUpdate("UPDATE deedpoll_ownedstage SET \"documentId\" = 'another' WHERE id = ?", stage.id());
        jdbc.update("UPDATE deedpoll_ownedstage SET state = 'Consumed' WHERE id = ?", stage.id());
        assertThat(state(stage.id())).isEqualTo("Consumed");
        // A record stage never takes a field and is never Queued.
        var record = new StageOwner(StageOwner.Kind.RECORD, newCase(), "staff");
        jdbc.update("UPDATE deedpoll_deedpoll SET \"ccdCaseReference\" = '1234123412341234' WHERE id = ?",
            record.id());
        var recordStage = track(staging(StagingPolicyTest.policy(5, 1000, 2), 1000)
            .admit(record, UUID.randomUUID(), file()));
        assertRefusedUpdate("UPDATE deedpoll_ownedstage SET field = 'ajuploadsupporting_multiupload_1' WHERE id = ?",
            recordStage.id());
        assertRefusedUpdate("UPDATE deedpoll_ownedstage SET state = 'Queued', \"caseId\" = ?, "
            + "\"documentTypeId\" = 't' WHERE id = ?", record.id(), recordStage.id());
        // An expired Staged stage is never Queued.
        var later = admit(staging, draft, SUPPORTING);
        jdbc.update("UPDATE deedpoll_ownedstage SET state = 'Expired' WHERE id = ?", later.id());
        assertRefusedUpdate("UPDATE deedpoll_ownedstage SET state = 'Queued', \"caseId\" = ?, "
            + "\"documentTypeId\" = 't' WHERE id = ?", caseId, later.id());
    }

    @Test
    void theQueueGoesWithItsCaseAndItsStageAndHoldsOnlyItsOwnShapes() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        var draft = draft("citizen-queue");
        String caseId = newCase();
        var first = admit(staging, draft, SUPPORTING);
        var second = admit(staging, draft, CONSENT);
        queue(first.id(), caseId, SUPPORTING.documentTypeId());
        queue(second.id(), caseId, CONSENT.documentTypeId());
        UUID row = enqueue(first.id(), caseId);
        final UUID other = enqueue(second.id(), caseId);
        assertThatThrownBy(() -> enqueue(first.id(), caseId)).isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForMap("""
            SELECT state, attempts, outcome, lease_owner FROM deedpoll_citizen_evidence WHERE id = ?""", row))
            .containsEntry("state", "Waiting").containsEntry("attempts", 0).containsEntry("outcome", null)
            .containsEntry("lease_owner", null);
        assertThatThrownBy(() -> jdbc.update(
            "UPDATE deedpoll_citizen_evidence SET state = 'Attaching' WHERE id = ?", row))
            .isInstanceOf(DataAccessException.class);
        jdbc.update("""
            UPDATE deedpoll_citizen_evidence SET state = 'Attaching', lease_owner = ?, lease_expires_at = now()
             WHERE id = ?""", UUID.randomUUID(), row);
        assertThatThrownBy(() -> jdbc.update(
            "UPDATE deedpoll_citizen_evidence SET state = 'Unknown', lease_owner = NULL, lease_expires_at = NULL "
                + "WHERE id = ?", row)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
            "UPDATE deedpoll_citizen_evidence SET outcome = 'not a code' WHERE id = ?", row))
            .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
            "UPDATE deedpoll_citizen_evidence SET attempts = -1 WHERE id = ?", row))
            .isInstanceOf(DataAccessException.class);
        jdbc.update("DELETE FROM deedpoll_ownedstage WHERE id = ?", first.id());
        assertThat(exists(row)).isFalse();
        cases.deleteById(caseId);
        createdCases.remove(caseId);
        assertThat(exists(other)).isFalse();
    }

    @Test
    void theConsentLetterHasItsOwnSeededTypeAndTheSupportingDocumentsReuseV39s() throws Exception {
        // Asserted against the migrations' text: other tests in this database clear the document types.
        assertThat(migration("V66__citizen_evidence_staging.sql"))
            .contains("'" + CONSENT.documentTypeId() + "', 'Consent letter to lodge on behalf of an adult'");
        assertThat(migration("V39__seed_supporting_document_types.sql"))
            .contains("('" + SUPPORTING.documentTypeId() + "', 'Other Supporting Document'");
        assertThat(EvidenceField.of("ajuploadsupporting_multiupload_1")).contains(SUPPORTING);
        assertThat(EvidenceField.of("consentlettertolodgeonbehalfofanadult_multiupload_1")).contains(CONSENT);
        assertThat(EvidenceField.of("ajuploadsupporting_multiupload_2")).isEmpty();
    }

    @Test
    void theFieldCheckAdmitsEveryEvidenceFieldAndRefusesAnotherName() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        var draft = draft("citizen-every-field");
        for (EvidenceField each : EvidenceField.values()) {
            var receipt = admit(staging, draft, each);
            assertThat(field(receipt.id())).isEqualTo(each.wireName());
        }
        var stage = admit(staging, draft, SUPPORTING);
        // A copy of an admitted Staged row, differing only in its id, operation id and field, so the CHECK is the one
        // thing it can fail. (An UPDATE of field would meet V66's trigger first, which refuses any change of field.)
        String copy = UUID.randomUUID().toString();
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO deedpoll_ownedstage
            SELECT (jsonb_populate_record(NULL::deedpoll_ownedstage, to_jsonb(s) || jsonb_build_object(
                'id', ?, 'operationId', ?, 'field', 'minorsconsentletter_multiupload_2'))).*
              FROM deedpoll_ownedstage s WHERE id = ?""", copy, UUID.randomUUID().toString(), stage.id()))
            .satisfies(refusal -> {
                var cause = org.springframework.core.NestedExceptionUtils.getMostSpecificCause(refusal);
                assertThat(cause).isInstanceOf(java.sql.SQLException.class)
                    .hasMessageContaining("\"deedpoll_ownedstage_field_check\"");
                assertThat(((java.sql.SQLException) cause).getSQLState()).isEqualTo("23514");
            });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_ownedstage WHERE id = ?", Integer.class, copy))
            .isZero();
    }

    @Test
    void everyEvidenceFieldsTypeIsSeededByAMigration() throws Exception {
        // Asserted against the migrations' text: other tests in this database clear the document types.
        var resolver = new org.springframework.core.io.support.PathMatchingResourcePatternResolver();
        StringBuilder seeds = new StringBuilder();
        for (var resource : resolver.getResources("classpath:db/migration/V*.sql")) {
            seeds.append(resource.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        }
        for (EvidenceField each : EvidenceField.values()) {
            assertThat(seeds.toString()).as(each.name()).contains("'" + each.documentTypeId() + "'");
        }
        assertThat(migration("V47__more_supporting_document_types.sql"))
            .contains(MINOR.documentTypeId()).contains("Minors Consent Letter (16-17 years)");
        assertThat(EvidenceField.of("minorsconsentletter_multiupload_1")).contains(MINOR);
        assertThat(migration("V69__citizen_court_consideration.sql"))
            .contains(COURT.documentTypeId()).contains("Evidence for a request to the court");
        assertThat(EvidenceField.of("courtconsiderationdocuments_multiupload_1")).contains(COURT);
    }

    @Test
    void submitsQueueFilesEachFieldUnderItsOwnType() {
        var staging = staging(policy(1000, 1000, 1000), 1000);
        var draft = draft("citizen-queue-types");
        String caseId = newCase();
        Map<String, EvidenceField> byStage = new java.util.HashMap<>();
        for (EvidenceField each : EvidenceField.values()) {
            byStage.put(admit(staging, draft, each).id(), each);
        }
        var repository = new uk.gov.hmcts.reform.deedpoll.repository.CitizenEvidenceRepository(jdbc);
        Integer queued = new TransactionTemplate(transactions).execute(status ->
            repository.queue(UUID.fromString(draft.id()), draft.subject(), caseId));
        assertThat(queued).isEqualTo(EvidenceField.values().length);
        byStage.forEach((stageId, each) -> {
            assertThat(state(stageId)).isEqualTo("Queued");
            assertThat(jdbc.queryForObject("SELECT \"documentTypeId\" FROM deedpoll_ownedstage WHERE id = ?",
                String.class, stageId)).as(each.name()).isEqualTo(each.documentTypeId());
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_evidence WHERE case_id = ?",
            Long.class, caseId)).isEqualTo(EvidenceField.values().length);
    }

    private static String migration(String name) throws java.io.IOException {
        return new org.springframework.core.io.ClassPathResource("db/migration/" + name)
            .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static StagingPolicy policy(long draftBytes, long citizenBytes, long draftTotal) {
        return StagingPolicyTest.policy(5, 1000, draftBytes, citizenBytes, draftTotal, 2);
    }

    private OwnedStaging staging(StagingPolicy policy, long draftTotal) {
        return new OwnedStaging(jdbc, transactions, policy, new StagedPayloads(jdbc, 10485760, draftTotal),
            cases, documents, types, Optional.of(mock(CdamDocumentUploads.class)),
            mock(CorrespondenceDocumentReader.class), uploadAudit);
    }

    private StageOwner draft(String subject) {
        return draft(subject, Instant.now().truncatedTo(ChronoUnit.MILLIS));
    }

    private StageOwner draft(String subject, Instant created) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO deedpoll_citizen_application (id, owner_uid, created_at, updated_at, expires_at)
            VALUES (?, ?, ?, ?, now() + interval '30 days')""", id, subject, Timestamp.from(created),
            Timestamp.from(created));
        synchronized (drafts) {
            drafts.add(id);
        }
        return new StageOwner(StageOwner.Kind.DRAFT, id.toString(), subject);
    }

    private OwnedStaging.Receipt admit(OwnedStaging staging, StageOwner owner, EvidenceField field) {
        return track(staging.admit(owner, field, UUID.randomUUID(), file()));
    }

    private OwnedStaging.Receipt track(OwnedStaging.Receipt receipt) {
        synchronized (stages) {
            if (!stages.contains(receipt.id())) {
                stages.add(receipt.id());
            }
        }
        return receipt;
    }

    private static UploadedFile file() {
        return UploadedFile.of(new byte[]{(byte) 255, (byte) 216, (byte) 255}, "evidence.jpg", "image/jpeg");
    }

    private String newCase() {
        String id = caseService.createDeedPoll(DeedPollPatch.of(Map.of("dateReceived", "2026-07-01T00:00:00.000Z")))
            .deedPoll().getId();
        createdCases.add(id);
        return id;
    }

    private void queue(String stageId, String caseId, String typeId) {
        jdbc.update("""
            UPDATE deedpoll_ownedstage SET state = 'Queued', "caseId" = ?, "documentTypeId" = ? WHERE id = ?""",
            caseId, typeId, stageId);
    }

    private UUID enqueue(String stageId, String caseId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO deedpoll_citizen_evidence (id, stage_id, case_id) VALUES (?, ?, ?)",
            id, stageId, caseId);
        return id;
    }

    private boolean exists(UUID row) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM deedpoll_citizen_evidence WHERE id = ?)",
            Boolean.class, row);
    }

    private void assertRefusedUpdate(String sql, Object... args) {
        assertThatThrownBy(() -> jdbc.update(sql, args)).isInstanceOf(DataAccessException.class);
    }

    private static void assertRefused(Runnable admission, StagingRefusal refusal) {
        assertThatThrownBy(admission::run).isInstanceOfSatisfying(StagingLimitError.class,
            error -> assertThat(error.refusal()).isEqualTo(refusal));
    }

    private String state(String id) {
        return jdbc.queryForObject("SELECT state FROM deedpoll_ownedstage WHERE id = ?", String.class, id);
    }

    private String field(String id) {
        return jdbc.queryForObject("SELECT field FROM deedpoll_ownedstage WHERE id = ?", String.class, id);
    }

    private long liveFiles(StageOwner draft) {
        return jdbc.queryForObject("""
            SELECT count(*) FROM deedpoll_ownedstage s JOIN deedpoll_stagedpayload p ON p.id = s.id
             WHERE s."ownerId" = ?""", Long.class, draft.id());
    }

    private long citizenBytes(String subject) {
        return jdbc.queryForObject("""
            SELECT coalesce(sum(s."sizeBytes"), 0) FROM deedpoll_ownedstage s
              JOIN deedpoll_stagedpayload p ON p.id = s.id WHERE s.subject = ?""", Long.class, subject);
    }

    private long citizenUsed() {
        return new TransactionTemplate(transactions).execute(status ->
            new StagedPayloads(jdbc, 1).used(StagedPayloads.Pool.CITIZEN));
    }

    private static List<Object> race(Callable<Object> first, Callable<Object> second) throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var futures = List.of(first, second).stream().map(work -> executor.submit(() -> {
                ready.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Race did not start");
                }
                try {
                    return work.call();
                } catch (ConflictError expected) {
                    return expected;
                }
            })).toList();
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(futures.get(0).get(20, TimeUnit.SECONDS), futures.get(1).get(20, TimeUnit.SECONDS));
        }
    }
}
