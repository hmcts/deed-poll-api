package uk.gov.hmcts.reform.deedpoll.domain.deletion;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.ccd.CcdProperties;
import uk.gov.hmcts.reform.deedpoll.ccd.DeedPollRetainAndDisposePolicy;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntities;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntry;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditValue;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;
import uk.gov.hmcts.reform.deedpoll.domain.deletion.ApplicationDeletionService.Admission;
import uk.gov.hmcts.reform.deedpoll.domain.deletion.ApplicationDeletionService.DeletionCommand;
import uk.gov.hmcts.reform.deedpoll.entity.AuditClock;
import uk.gov.hmcts.reform.deedpoll.repository.CaseLastChanged;
import uk.gov.hmcts.reform.deedpoll.repository.DeletionRequestRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeletionWorkRepository;
import uk.gov.hmcts.reform.deedpoll.storage.LocalFilesystemDocumentStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Local finalisation of an application deletion against real Postgres (plan 20261118-dm-application-deletion, Task 6):
 * a populated application is removed with every child, owned stage, binary and SDK copy, its audit values are disposed
 * and its events kept, one {@code CASE_DELETED} is recorded under the original Delivery Manager, and the request
 * becomes a tombstone. Refusals and failures roll it all back and leave the request resumable.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class DeletionFinalisationTest extends AbstractPostgresContainerTest {

    /** The cleanup worker's maxAttempts in these tests: the steps' tries and, since V53, finalisation's too. */
    private static final int MAX_ATTEMPTS = 3;
    private static final CurrentUser DELIVERY_MANAGER =
        CurrentUser.currentUser(List.of(Role.DELIVERY_MANAGER), "Dee Manager", "finalisation-dm");
    private static final LocalDateTime MODIFIED = LocalDateTime.of(2026, 11, 18, 9, 30, 15, 250_000_000);
    private static final String NOTE = "Duplicate of an application keyed in the same morning";
    private static final Duration POLL = Duration.ofHours(1);

    @Autowired
    private CaseLastChanged lastChanged;

    @Autowired
    private ApplicationDeletionService deletions;

    @Autowired
    private DeletionRequestRepository requests;

    @Autowired
    private DeletionWorkRepository work;

    @Autowired
    private DeletionFinalisation finalisation;

    @Autowired
    private DeedPollRetainAndDisposePolicy policy;

    @Autowired
    private AuditTrail audit;

    @Autowired
    private CcdProperties ccd;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactions;

    @TempDir
    private Path documents;

    private DeletionCleanup cleanup;
    private final List<String> fixtures = new ArrayList<>();
    private final List<Long> ccdCases = new ArrayList<>();
    private final List<UUID> masters = new ArrayList<>();

    @BeforeEach
    void setUp() {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("store", new LocalFilesystemDocumentStore(documents.toString()));
        cleanup = new DeletionCleanup(work, requests, beans.getBeanProvider(LocalFilesystemDocumentStore.class),
            transactions, new DeletionCleanupProperties(false, Duration.ofMinutes(5), 10, Duration.ofMinutes(5),
                                                        MAX_ATTEMPTS, Duration.ofMinutes(1), POLL),
            finalisation, AuditClock::now);
        jdbc.update("""
            update deedpoll_deletion_request set next_attempt_at = next_attempt_at + interval '100 years'
             where status in ('Pending', 'InProgress', 'AwaitingDisposal')
            """);
    }

    @AfterEach
    void cleanUp() {
        jdbc.execute("DROP TRIGGER IF EXISTS finalisation_test_failure ON deedpoll_audit_event");
        jdbc.execute("DROP TRIGGER IF EXISTS finalisation_test_refusal ON deedpoll_deedpoll");
        jdbc.execute("DROP FUNCTION IF EXISTS finalisation_test_failure()");
        jdbc.execute("DROP FUNCTION IF EXISTS finalisation_test_refusal()");
        for (String id : fixtures) {
            jdbc.update("DELETE FROM deedpoll_deletion_request WHERE case_id = ?", id);
            jdbc.update("DELETE FROM deedpoll_stagedpayload WHERE id IN (SELECT \"documentId\" "
                            + "FROM deedpoll_deedpreparation WHERE \"deedPollId\" = ?)", id);
            jdbc.update("DELETE FROM deedpoll_ownedstage WHERE \"ownerId\" = ? OR \"caseId\" = ?", id, id);
            jdbc.update("DELETE FROM deedpoll_deedpoll WHERE id = ?", id);
        }
        for (Long reference : ccdCases) {
            jdbc.update("DELETE FROM ccd.case_data WHERE reference = ?", reference);
        }
        for (UUID master : masters) {
            jdbc.update("DELETE FROM deedpoll_master_email WHERE master_id = ?", master);
            jdbc.update("DELETE FROM deedpoll_master WHERE id = ?", master);
        }
        DeletionTestDocumentType.removeIfUnused(jdbc);
    }

    // --- the journeys -----------------------------------------------------------------------------------------------

    @Test
    @DisplayName("a populated, migrated, unlinked application is removed whole; its events and the other case survive")
    void populatedUnlinked() throws IOException {
        String id = populated(true);
        String survivor = populated(false);
        String key = localDocument(id);
        final String stage = ownedStage(id);
        UUID master = master();
        UUID referral = referral(id, master);
        UUID kept = referral(survivor, master);
        final UUID email = masterEmail(master, referral, kept);
        final List<Map<String, Object>> counters = jdbc.queryForList("SELECT * FROM deedpoll_referencecounter");
        final DeletionRequest request = admit(id, "DUPLICATE");

        assertThat(process()).hasValueSatisfying(made -> assertThat(made.status()).isEqualTo(DeletionStatus.Completed));

        assertThat(documents.resolve(key)).doesNotExist();
        for (String table : List.of("deedpoll_deedpoll\" WHERE id", "deedpoll_notes\" WHERE \"deedPollId\"",
                                    "deedpoll_witness\" WHERE \"deedPollId\"",
                                    "deedpoll_supportingdocument\" WHERE \"deedPollId\"",
                                    "deedpoll_referral\" WHERE \"deedPollId\"",
                                    "deedpoll_notification\" WHERE \"deedPollId\"",
                                    "deedpoll_ccdcreationattempt\" WHERE \"deedPollId\"")) {
            assertThat(count("SELECT count(*) FROM \"" + table + " = ?", id)).as(table).isZero();
        }
        assertThat(count("SELECT count(*) FROM deedpoll_ownedstage WHERE id = ?", stage)).isZero();
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event_value v JOIN deedpoll_audit_event e "
                             + "ON e.id = v.event_id WHERE e.case_id = ?", id)).as("values disposed").isZero();
        assertThat(jdbc.queryForList("SELECT action FROM deedpoll_audit_event WHERE case_id = ? ORDER BY id",
                                     String.class, id))
            .as("every event kept, and one completion").containsExactly("CASE_UPDATED", "CASE_DELETION_REQUESTED",
                                                                        "CASE_DELETED");
        Map<String, Object> deleted = jdbc.queryForMap("""
            SELECT actor_id, actor_name, fields, detail::text AS detail FROM deedpoll_audit_event
             WHERE case_id = ? AND action = 'CASE_DELETED'
            """, id);
        assertThat(deleted).containsEntry("actor_id", DELIVERY_MANAGER.userId())
            .containsEntry("actor_name", "Dee Manager");
        assertThat((String) deleted.get("detail")).contains("\"deletionReason\": \"DUPLICATE\"")
            .contains("\"deletionRequestId\": \"" + request.id() + "\"").doesNotContain(NOTE);
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event_value v JOIN deedpoll_audit_event e "
                             + "ON e.id = v.event_id WHERE e.case_id = ?", survivor)).as("not another case's").isOne();

        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", survivor)).isOne();
        assertThat(count("SELECT count(*) FROM deedpoll_notes WHERE \"deedPollId\" = ?", survivor)).isOne();
        assertThat(count("SELECT count(*) FROM deedpoll_referral WHERE id = ?", kept)).isOne();
        assertThat(count("SELECT count(*) FROM deedpoll_master_email WHERE id = ?", email))
            .as("the shared Master email is kept").isOne();
        assertThat(jdbc.queryForList("SELECT * FROM deedpoll_referencecounter")).as("no counter moves")
            .isEqualTo(counters);

        DeletionRequest tombstone = reread(request);
        assertThat(tombstone.status()).isEqualTo(DeletionStatus.Completed);
        assertThat(tombstone.completedAt()).isNotNull();
        assertThat(tombstone.reason()).isEqualTo(DeletionReason.DUPLICATE);
        assertThat(tombstone.note().value()).isEqualTo(NOTE);
        assertThat(tombstone.requestedBySubject()).isEqualTo(DELIVERY_MANAGER.userId());
        assertThat(tombstone.owner()).isNull();
        assertThat(tombstone.failure()).isNull();
        assertThat(jdbc.queryForList("""
            SELECT kind || ':' || state || ':' || outcome || ':' || coalesce(locator, '-') || ':'
                   || coalesce(item_id, '-') FROM deedpoll_deletion_step WHERE request_id = ?
            """, String.class, request.id()))
            .as("outcome codes only").containsExactlyInAnyOrder("LOCAL_DOCUMENT:Done:DELETED:-:-",
                                                                "OWNED_STAGE:Done:DELETED:-:-");
    }

    @Test
    @DisplayName("finalisation clears a citizen draft's link to the case and leaves the draft")
    void clearsDraftLink() {
        String id = populated(false);
        UUID draft = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO deedpoll_citizen_application (id, owner_uid, expires_at, deed_poll_id)
            VALUES (?, 'finalisation-citizen', now() + interval '1 day', ?::uuid),
                   (?, 'finalisation-citizen', now() + interval '1 day', ?::uuid)
            """, draft, id, other, UUID.randomUUID());
        try {
            admit(id, "DUPLICATE");

            assertThat(process()).hasValueSatisfying(
                made -> assertThat(made.status()).isEqualTo(DeletionStatus.Completed));

            assertThat(jdbc.queryForObject("SELECT deed_poll_id FROM deedpoll_citizen_application WHERE id = ?",
                                           UUID.class, draft)).isNull();
            assertThat(jdbc.queryForObject("SELECT deed_poll_id FROM deedpoll_citizen_application WHERE id = ?",
                                           UUID.class, other)).as("another case's link is kept").isNotNull();
        } finally {
            jdbc.update("DELETE FROM deedpoll_citizen_application WHERE owner_uid = 'finalisation-citizen'");
        }
    }

    @Test
    @DisplayName("a linked case completes only after Retain and Dispose, with the SDK's copy gone")
    void linked() throws IOException {
        String id = populated(false);
        final long reference = link(id);
        localDocument(id);
        cdamDocument(id);
        final DeletionRequest request = admit(id, "CREATED_IN_ERROR");

        assertThat(process()).hasValueSatisfying(made ->
            assertThat(made.status()).isEqualTo(DeletionStatus.InProgress));
        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).as("not before CCD").isOne();

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            policy.dispose(reference);
            jdbc.update("DELETE FROM ccd.case_data WHERE reference = ?", reference);
        });
        assertThat(process()).hasValueSatisfying(made -> assertThat(made.status()).isEqualTo(DeletionStatus.Completed));

        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).isZero();
        assertThat(count("SELECT count(*) FROM ccd.case_data WHERE reference = ?", reference)).isZero();
        assertThat(reread(request).ccdCaseReference()).as("the tombstone names the CCD case")
            .isEqualTo(String.valueOf(reference));
        assertThat(jdbc.queryForList("SELECT kind || ':' || outcome FROM deedpoll_deletion_step WHERE request_id = ?",
                                     String.class, request.id()))
            .containsExactlyInAnyOrder("LOCAL_DOCUMENT:DELETED", "CDAM_DOCUMENT:DISPOSED_BY_CCD",
                                       "CCD_DISPOSAL:DISPOSED_BY_CCD");
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event WHERE case_id = ? AND action = 'CASE_DELETED'",
                         id)).isOne();
    }

    @Test
    @DisplayName("the SDK still holding its copy refuses finalisation: nothing local is removed")
    void ccdCopyPresent() {
        String id = populated(false);
        final long reference = link(id);
        DeletionRequest request = admit(id, "CREATED_IN_ERROR");
        // Recorded done without the SDK's delete: only a bug or a hand edit could leave this.
        jdbc.update("""
            UPDATE deedpoll_deletion_step SET state = 'Done', outcome = 'DISPOSED_BY_CCD', completed_at = now()
             WHERE request_id = ?
            """, request.id());

        assertThat(process()).hasValueSatisfying(made ->
            assertThat(made.failure()).isEqualTo(DeletionFailure.CCD_COPY_PRESENT));

        assertThat(reread(request).status()).isEqualTo(DeletionStatus.NeedsAttention);
        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).isOne();
        assertThat(count("SELECT count(*) FROM ccd.case_data WHERE reference = ?", reference)).isOne();
        assertNoCompletion(id);
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event_value v JOIN deedpoll_audit_event e "
                             + "ON e.id = v.event_id WHERE e.case_id = ?", id)).as("values kept").isOne();
    }

    @Test
    @DisplayName("retained deed bytes that appeared after admission refuse finalisation: nothing local is removed")
    void retainedPayloadRefuses() {
        String id = populated(false);
        final DeletionRequest request = admit(id, "CREATED_IN_ERROR");
        String document = UUID.randomUUID().toString();
        pastTheFence("deedpoll_deedpreparation", () -> jdbc.update("""
            INSERT INTO deedpoll_deedpreparation
                ("deedPollId", "documentId", template, "originalName", "mimeType", "sizeBytes", checksum)
            VALUES (?, ?, 'ADULT', 'deed.docx', 'application/test', 3, encode(sha256(decode('010203', 'hex')), 'hex'))
            """, id, document));
        jdbc.update("""
            INSERT INTO deedpoll_stagedpayload (id, content, "sizeBytes", checksum)
            VALUES (?, decode('010203', 'hex'), 3, encode(sha256(decode('010203', 'hex')), 'hex'))
            """, document);

        assertThat(process()).hasValueSatisfying(made ->
            assertThat(made.failure()).isEqualTo(DeletionFailure.RETAINED_PAYLOAD));
        assertThat(reread(request).status()).isEqualTo(DeletionStatus.NeedsAttention);
        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).isOne();
        assertNoCompletion(id);
    }

    @Test
    @DisplayName("an owned stage the inventory never listed refuses finalisation, and the listed work rolls back")
    void unlistedOwnedStageRefuses() {
        String id = populated(false);
        DeletionRequest request = admit(id, "CREATED_IN_ERROR");
        final String unlisted = UUID.randomUUID().toString();
        pastTheFence("deedpoll_ownedstage", () -> jdbc.update("""
            INSERT INTO deedpoll_ownedstage
              (id, "ownerKind", "ownerId", subject, "operationId", "originalName", "mimeType", "sizeBytes",
               checksum, "createdOn", "expiresOn", state)
            VALUES (?, 'RECORD', ?, 'synthetic-subject', ?, 'synthetic.pdf', 'application/pdf', 3,
                    encode(sha256(decode('010203', 'hex')), 'hex'),
                    CURRENT_TIMESTAMP - interval '2 hours', CURRENT_TIMESTAMP + interval '1 hour', 'Removed')
            """, unlisted, id, UUID.randomUUID()));

        assertThat(process()).hasValueSatisfying(made ->
            assertThat(made.failure()).isEqualTo(DeletionFailure.UNLISTED_OWNED_STAGE));
        assertThat(reread(request).status()).isEqualTo(DeletionStatus.NeedsAttention);
        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).isOne();
        assertThat(count("SELECT count(*) FROM deedpoll_ownedstage WHERE id = ?", unlisted)).isOne();
        assertNoCompletion(id);
    }

    @Test
    @DisplayName("a document deletion that has not completed refuses finalisation, so its request is never cascaded "
        + "away; a completed receipt is cascaded with the case")
    void unresolvedDocumentDeletionRefuses() {
        String id = populated(false);
        DeletionRequest request = admit(id, "CREATED_IN_ERROR");
        UUID receipt = UUID.randomUUID();
        UUID unresolved = UUID.randomUUID();
        pastTheFence("deedpoll_document_deletion_request", () -> {
            documentRequest(receipt, id, "Completed");
            documentRequest(unresolved, id, "InProgress");
        });

        assertThat(process()).hasValueSatisfying(made ->
            assertThat(made.failure()).isEqualTo(DeletionFailure.DOCUMENT_DELETION_UNRESOLVED));
        assertThat(reread(request).status()).isEqualTo(DeletionStatus.NeedsAttention);
        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).isOne();
        assertThat(count("SELECT count(*) FROM deedpoll_document_deletion_request WHERE case_id = ?", id))
            .isEqualTo(2);
        assertNoCompletion(id);

        jdbc.update("DELETE FROM deedpoll_document_deletion_request WHERE id = ?", unresolved);
        jdbc.update("UPDATE deedpoll_deletion_request SET status = 'InProgress', failure = NULL WHERE id = ?",
                    request.id());
        due(request);
        process();
        assertThat(reread(request).status()).isEqualTo(DeletionStatus.Completed);
        assertThat(count("SELECT count(*) FROM deedpoll_document_deletion_request WHERE id = ?", receipt)).isZero();
    }

    /** A document deletion request as V51 holds it: a Completed receipt, or one still held with its reason. */
    private void documentRequest(UUID requestId, String caseId, String status) {
        boolean completed = "Completed".equals(status);
        jdbc.update("""
            INSERT INTO deedpoll_document_deletion_request (id, case_id, document_id, idempotency_key, reason,
                document_name, fingerprint, expected_document_version, requested_by_subject, requested_by_name,
                requested_at, status, completed_at)
            VALUES (?, ?, ?, ?, ?, ?, repeat('a', 64), 1, 'finalisation-caseworker', 'Casey Worker', now(), ?, ?)
            """, requestId, caseId, UUID.randomUUID().toString(), UUID.randomUUID(),
                    completed ? null : "Uploaded in error", completed ? null : "Evidence", status,
                    completed ? Timestamp.valueOf(AuditClock.now()) : null);
    }

    @Test
    @DisplayName("a finalisation that fails on every pass stops at maxAttempts as NeedsAttention, not a retry for ever")
    void persistentFinalisationFailureIsCapped() throws IOException {
        String id = populated(false);
        localDocument(id);
        final DeletionRequest request = admit(id, "CREATED_IN_ERROR");
        jdbc.execute("""
            CREATE FUNCTION finalisation_test_failure() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
                IF NEW.action = 'CASE_DELETED' THEN
                    RAISE EXCEPTION 'synthetic persistent failure';
                END IF;
                RETURN NEW;
            END;
            $$
            """);
        jdbc.execute("""
            CREATE TRIGGER finalisation_test_failure BEFORE INSERT ON deedpoll_audit_event
                FOR EACH ROW EXECUTE FUNCTION finalisation_test_failure()
            """);
        final int cap = MAX_ATTEMPTS;

        for (int pass = 1; pass < cap; pass++) {
            assertThat(process()).as("pass %d", pass).hasValueSatisfying(made -> {
                assertThat(made.status()).isEqualTo(DeletionStatus.InProgress);
                assertThat(made.failure()).isNull();
            });
            due(request);
        }
        assertThat(process()).as("pass %d", cap).hasValueSatisfying(made -> {
            assertThat(made.status()).isEqualTo(DeletionStatus.NeedsAttention);
            assertThat(made.failure()).isEqualTo(DeletionFailure.LOCAL_FINALISATION_REFUSED);
        });

        assertThat(reread(request).status()).isEqualTo(DeletionStatus.NeedsAttention);
        assertThat(jdbc.queryForObject("SELECT finalise_attempts FROM deedpoll_deletion_request WHERE id = ?",
                                       Integer.class, request.id())).isEqualTo(cap);
        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).as("nothing removed").isOne();
        assertNoCompletion(id);
        due(request);
        assertThat(process()).as("a request needing attention is not claimed again").isEmpty();
    }

    @Test
    @DisplayName("an audit failure rolls finalisation back; a retry after external completion records one completion")
    void auditFailureThenRetry() throws IOException {
        String id = populated(false);
        final String key = localDocument(id);
        final DeletionRequest request = admit(id, "CREATED_IN_ERROR");
        jdbc.execute("""
            CREATE FUNCTION finalisation_test_failure() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
                IF NEW.action = 'CASE_DELETED' THEN
                    RAISE EXCEPTION 'synthetic audit failure';
                END IF;
                RETURN NEW;
            END;
            $$
            """);
        jdbc.execute("""
            CREATE TRIGGER finalisation_test_failure BEFORE INSERT ON deedpoll_audit_event
                FOR EACH ROW EXECUTE FUNCTION finalisation_test_failure()
            """);

        assertThat(process()).hasValueSatisfying(made -> {
            assertThat(made.status()).isEqualTo(DeletionStatus.InProgress);
            assertThat(made.failure()).isNull();
        });
        assertThat(documents.resolve(key)).as("the external step stays done").doesNotExist();
        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).isOne();
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event_value v JOIN deedpoll_audit_event e "
                             + "ON e.id = v.event_id WHERE e.case_id = ?", id)).as("values kept").isOne();
        assertNoCompletion(id);
        assertThat(reread(request).status()).isEqualTo(DeletionStatus.InProgress);
        assertThat(jdbc.queryForObject("SELECT locator FROM deedpoll_deletion_step WHERE request_id = ?",
                                       String.class, request.id())).as("the inventory is kept").isEqualTo(key);

        jdbc.execute("DROP TRIGGER finalisation_test_failure ON deedpoll_audit_event");
        assertThat(process()).as("backed off").isEmpty();
        due(request);
        assertThat(process()).hasValueSatisfying(made -> assertThat(made.status()).isEqualTo(DeletionStatus.Completed));
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event WHERE case_id = ? AND action = 'CASE_DELETED'",
                         id)).isOne();
        assertThat(jdbc.queryForObject("SELECT outcome FROM deedpoll_deletion_step WHERE request_id = ?",
                                       String.class, request.id())).as("not redone").isEqualTo("DELETED");
    }

    @Test
    @DisplayName("the database refusing the delete is NeedsAttention, with nothing removed")
    void databaseRefusal() {
        String id = populated(false);
        final DeletionRequest request = admit(id, "CREATED_IN_ERROR");
        jdbc.execute("""
            CREATE FUNCTION finalisation_test_refusal() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
                RAISE EXCEPTION 'synthetic restriction' USING ERRCODE = '23503';
            END;
            $$
            """);
        jdbc.execute("""
            CREATE TRIGGER finalisation_test_refusal BEFORE DELETE ON deedpoll_deedpoll
                FOR EACH ROW EXECUTE FUNCTION finalisation_test_refusal()
            """);

        assertThat(process()).hasValueSatisfying(made ->
            assertThat(made.failure()).isEqualTo(DeletionFailure.LOCAL_FINALISATION_REFUSED));
        assertThat(reread(request).status()).isEqualTo(DeletionStatus.NeedsAttention);
        assertThat(reread(request).failure()).isEqualTo("LOCAL_FINALISATION_REFUSED");
        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).isOne();
        assertNoCompletion(id);
    }

    @Test
    @DisplayName("a worker whose lease lapsed finalises nothing; the one that took over completes it once")
    void leaseLost() {
        String id = populated(false);
        DeletionRequest request = admit(id, "CREATED_IN_ERROR");
        UUID first = UUID.randomUUID();
        assertThat(cleanup.claim(first)).contains(request.id());
        jdbc.update("UPDATE deedpoll_deletion_request SET lease_until = ? WHERE id = ?",
                    Timestamp.valueOf(AuditClock.now().minusSeconds(1)), request.id());
        UUID second = UUID.randomUUID();
        assertThat(cleanup.claim(second)).contains(request.id());

        assertThat(cleanup.process(request.id(), first)).isEmpty();
        assertThat(count("SELECT count(*) FROM deedpoll_deedpoll WHERE id = ?", id)).isOne();
        assertThat(cleanup.process(request.id(), second)).hasValueSatisfying(made ->
            assertThat(made.status()).isEqualTo(DeletionStatus.Completed));
        assertThat(cleanup.process(request.id(), second)).as("a completed request is held by nobody").isEmpty();
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event WHERE case_id = ? AND action = 'CASE_DELETED'",
                         id)).isOne();
    }

    @Test
    @DisplayName("a replay of the same key after completion answers the tombstone and deletes nothing more")
    void replayAfterCompletion() {
        String id = populated(false);
        UUID key = UUID.randomUUID();
        DeletionRequest request = deletions.request(DELIVERY_MANAGER, id,
            new DeletionCommand(key, "CREATED_IN_ERROR", NOTE, reviewed(id))).request();
        DeletionGracePeriods.elapse(jdbc, request.id());
        assertThat(process()).isPresent();

        Admission replay = deletions.request(DELIVERY_MANAGER, id,
            new DeletionCommand(key, "CREATED_IN_ERROR", NOTE, request.expectedLastChangedOn()));

        assertThat(replay.admitted()).isFalse();
        assertThat(replay.request().id()).isEqualTo(request.id());
        assertThat(replay.request().status()).isEqualTo(DeletionStatus.Completed);
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event WHERE case_id = ?", id)).isEqualTo(3);
    }

    // --- fixtures ---------------------------------------------------------------------------------------------------

    private Optional<DeletionProgress.Decision> process() {
        UUID owner = UUID.randomUUID();
        return cleanup.claim(owner).flatMap(claimed -> cleanup.process(claimed, owner));
    }

    private void assertNoCompletion(String caseId) {
        assertThat(count("SELECT count(*) FROM deedpoll_audit_event WHERE case_id = ? AND action = 'CASE_DELETED'",
                         caseId)).isZero();
    }

    /** What the case detail would publish as lastChangedOn: the fixture's own audited write is newer than MODIFIED. */
    private LocalDateTime reviewed(String caseId) {
        return lastChanged.of(caseId).orElseThrow();
    }

    /** Admitted, and its grace period already over: the worker may claim it now. */
    private DeletionRequest admit(String caseId, String reason) {
        DeletionRequest request = deletions.request(DELIVERY_MANAGER, caseId,
            new DeletionCommand(UUID.randomUUID(), reason, NOTE, reviewed(caseId))).request();
        DeletionGracePeriods.elapse(jdbc, request.id());
        return reread(request);
    }

    private DeletionRequest reread(DeletionRequest request) {
        return requests.findById(request.id()).orElseThrow();
    }

    private void due(DeletionRequest request) {
        jdbc.update("UPDATE deedpoll_deletion_request SET next_attempt_at = ? WHERE id = ?",
                    Timestamp.valueOf(AuditClock.now().minusSeconds(1)), request.id());
    }

    /** A write V49 would refuse, made anyway: the state only a fence bug or a hand edit could leave behind. */
    private void pastTheFence(String table, Runnable write) {
        jdbc.execute("ALTER TABLE " + table + " DISABLE TRIGGER deedpoll_deletion_fence");
        try {
            write.run();
        } finally {
            jdbc.execute("ALTER TABLE " + table + " ENABLE TRIGGER deedpoll_deletion_fence");
        }
    }

    private int count(String sql, Object... arguments) {
        return jdbc.queryForObject(sql, Integer.class, arguments);
    }

    /**
     * A case with a note, a witness, an unclaimed email and a settled CCD creation attempt, and one audit event
     * carrying a value row; {@code migrated} as the Power App import marked its records.
     */
    private String populated(boolean migrated) {
        String id = UUID.randomUUID().toString();
        fixtures.add(id);
        jdbc.update("""
            INSERT INTO deedpoll_deedpoll (id, "modifiedOn", type, state, "displayReference", "migratedRecord")
            VALUES (?, ?, 'Adult'::"DeedPollType", 'Enroled', ?, ?)
            """, id, Timestamp.valueOf(MODIFIED), "final-" + id, migrated);
        jdbc.update("""
            INSERT INTO deedpoll_notes (id, "deedPollId", note, "modifiedOn") VALUES (?, ?, 'A note', now())
            """, UUID.randomUUID().toString(), id);
        jdbc.update("""
            INSERT INTO deedpoll_witness
                (id, "deedPollId", "witnessName", "witnessAddress", "witnessOccupation", declarant, "modifiedOn")
            VALUES (?, ?, 'Witness', 'Address', 'Occupation', false, now())
            """, UUID.randomUUID().toString(), id);
        jdbc.update("""
            INSERT INTO deedpoll_notification (id, "deedPollId", "requestId", template, "exclusionGroup", recipient,
                personalisation, state, attempts, "nextAttemptAt", "createdBy", "createdOn", "modifiedOn")
            VALUES (?, ?, ?, 'APPLICATION_REJECTED', 'REFERRAL_OUTCOME', 'applicant@example.com', '{}'::jsonb,
                    'Pending', 0, ?, 'Fixture', now(), now())
            """, UUID.randomUUID(), id, UUID.randomUUID(), Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC)));
        jdbc.update("""
            INSERT INTO deedpoll_ccdcreationattempt (id, "deedPollId", "operationId", status, "modifiedOn",
                "submissionMayHaveReached", "provenNothingCreated")
            VALUES (?, ?, ?, 'Pending'::"CcdCreationAttemptStatus", now(), false, false)
            """, UUID.randomUUID(), id, UUID.randomUUID());
        new TransactionTemplate(transactions).executeWithoutResult(status -> audit.record(
            AuditEntry.of(AuditAction.CASE_UPDATED, AuditActor.of(DELIVERY_MANAGER), AuditEntities.CASE, id, id)
                .withFields(List.of("newForename")),
            List.of(AuditValue.of("newForename", "Old", "New"))));
        return id;
    }

    private String localDocument(String caseId) throws IOException {
        String key = UUID.randomUUID().toString();
        DeletionTestDocumentType.ensure(jdbc);
        jdbc.update("""
            INSERT INTO deedpoll_supportingdocument (id, "deedPollId", direction, name, "documentTypeId",
                "storageKey", "modifiedOn", "storageState")
            VALUES (?, ?, 'Incoming', 'Evidence', 'deletion-test-evidence',
                    ?, now(), 'Local')
            """, UUID.randomUUID().toString(), caseId, key);
        Files.writeString(documents.resolve(key), "applicant evidence");
        return key;
    }

    private void cdamDocument(String caseId) {
        DeletionTestDocumentType.ensure(jdbc);
        jdbc.update("""
            INSERT INTO deedpoll_supportingdocument (id, "deedPollId", direction, name, "documentTypeId",
                "modifiedOn", "storageState", "cdamDocumentId")
            VALUES (?, ?, 'Incoming', 'Evidence', 'deletion-test-evidence',
                    now(), 'Attached', ?)
            """, UUID.randomUUID().toString(), caseId, UUID.randomUUID());
    }

    /** An owned stage that was consumed by a promotion onto the case: no bytes left, so admission lists it. */
    private String ownedStage(String caseId) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO deedpoll_ownedstage
              (id, "ownerKind", "ownerId", subject, "operationId", "originalName", "mimeType", "sizeBytes",
               checksum, "createdOn", "expiresOn", state)
            VALUES (?, 'RECORD', ?, 'synthetic-subject', ?, 'synthetic.pdf', 'application/pdf', 3,
                    encode(sha256(decode('010203', 'hex')), 'hex'),
                    CURRENT_TIMESTAMP - interval '2 hours', CURRENT_TIMESTAMP + interval '1 hour', 'Removed')
            """, id, caseId, UUID.randomUUID());
        return id;
    }

    private long link(String caseId) {
        long reference = 1_000_000_000_000_000L + Math.floorMod(UUID.randomUUID().getMostSignificantBits(),
                                                                  8_999_999_999_999_999L);
        ccdCases.add(reference);
        jdbc.update("UPDATE deedpoll_deedpoll SET \"ccdCaseReference\" = ? WHERE id = ?", String.valueOf(reference),
                    caseId);
        jdbc.update("""
            INSERT INTO ccd.case_data (reference, id, security_classification, jurisdiction, case_type_id, state, data)
            VALUES (?, ?, 'PUBLIC', ?, ?, 'Registered', '{}')
            """, reference, reference, ccd.jurisdictionId(), ccd.caseTypeId());
        return reference;
    }

    private UUID master() {
        UUID id = UUID.randomUUID();
        masters.add(id);
        jdbc.update("""
            INSERT INTO deedpoll_master (id, name, email, created_at, created_by_id, created_by_name)
            VALUES (?, 'Master Final', ?, now(), 'fixture', 'Fixture')
            """, id, id + "@example.com");
        return id;
    }

    private UUID referral(String caseId, UUID master) {
        UUID id = UUID.randomUUID();
        Timestamp assigned = Timestamp.valueOf(LocalDateTime.now(ZoneOffset.UTC).minusDays(1));
        jdbc.update("""
            INSERT INTO deedpoll_referral (id, "deedPollId", "state", "urgency", "claimedBy", "claimedById",
                "claimedAt", "assignedMasterId", "assignedAt", "modifiedOn")
            VALUES (?, ?, 'Claimed'::"ReferralState", 'Normal'::"Urgency", 'Master Final', 'judge', ?, ?, ?, now())
            """, id, caseId, assigned, master, assigned);
        return id;
    }

    private UUID masterEmail(UUID master, UUID... referrals) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO deedpoll_master_email (id, master_id, kind, period_key, referral_ids, state, created_at)
            VALUES (?, ?, 'REMINDER', ?, ?, 'Sent', ?)
            """, id, master, "final-" + id, referrals, LocalDateTime.now());
        return id;
    }
}
