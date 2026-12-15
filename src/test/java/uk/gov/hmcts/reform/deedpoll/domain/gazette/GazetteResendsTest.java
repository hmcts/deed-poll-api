package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.ForbiddenError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteResends.Admission;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real PostgreSQL: admission of a resend, its refusals and repeats, and that the batch itself is never written. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "deedpoll.gazette.enabled=true", "notify.api-key=synthetic-not-used",
    "notify.email-reply-to-id=10000000-0000-0000-0000-000000000001", "notify.document-retention-weeks=4",
    "notify.templates.gazette=20000000-0000-0000-0000-000000000001",
    "notify.templates.gazette-four-sheets=20000000-0000-0000-0000-000000000002"
})
class GazetteResendsTest extends AbstractPostgresContainerTest {
    private static final String SUBJECT = "gazette-resend-test";
    private static final CurrentUser TEAM_LEADER =
        CurrentUser.currentUser(List.of(Role.TEAM_LEADER), "Gazette Team Leader", SUBJECT);
    private static final CurrentUser CASEWORKER =
        CurrentUser.currentUser(List.of(Role.CASEWORKER), "Caseworker", "gazette-resend-caseworker");

    @Autowired
    private GazetteResends resends;
    @Autowired
    private GazetteResendStatuses statuses;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PlatformTransactionManager transactions;

    private final List<String> fixtureCases = new ArrayList<>();
    private Map<String, Object> oldSettings;

    @BeforeEach
    void configureRecipient() {
        oldSettings = jdbc.queryForMap("SELECT * FROM deedpoll_gazette_settings WHERE id = 1");
        setRecipient("gazette@example.com", 1);
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_gazette_resend WHERE submitted_by_id = ?", SUBJECT);
        for (String id : fixtureCases) {
            jdbc.update("DELETE FROM deedpoll_gazette_reservation WHERE deed_poll_id = ?", id);
            jdbc.update("DELETE FROM deedpoll_gazette_notice_batch_case WHERE deed_poll_id = ?", id);
            jdbc.update("DELETE FROM deedpoll_gazette_request_case WHERE deed_poll_id = ?", id);
        }
        jdbc.update("DELETE FROM deedpoll_gazette_request_file_content WHERE batch_id IN "
            + "(SELECT id FROM deedpoll_gazette_request WHERE submitted_by_id = ?)", SUBJECT);
        jdbc.update("DELETE FROM deedpoll_gazette_request_file WHERE batch_id IN "
            + "(SELECT id FROM deedpoll_gazette_request WHERE submitted_by_id = ?)", SUBJECT);
        jdbc.update("DELETE FROM deedpoll_gazette_request WHERE submitted_by_id = ?", SUBJECT);
        jdbc.update("DELETE FROM deedpoll_gazette_notice_batch WHERE sent_by_id = ?", SUBJECT);
        for (String id : fixtureCases) {
            jdbc.update("DELETE FROM deedpoll_deedpoll WHERE id = ?", id);
        }
        jdbc.update("""
            UPDATE deedpoll_gazette_settings SET recipient_email = ?, revision = ?, updated_at = ?,
                updated_by_id = ?, updated_by_name = ? WHERE id = 1
            """, oldSettings.get("recipient_email"), oldSettings.get("revision"), oldSettings.get("updated_at"),
            oldSettings.get("updated_by_id"), oldSettings.get("updated_by_name"));
    }

    @Test
    void admitsAResendWithItsFrozenRecipientAndConfigurationAndLeavesTheBatchUntouched() {
        UUID batch = sentBatch(1, 0);
        Map<String, Object> before = batchEvidence(batch);
        Admission admission = resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1);
        GazetteResend row = admission.resend();
        assertThat(admission.claim()).isNotNull();
        assertThat(admission.claim().resendId()).isEqualTo(row.id());
        assertThat(row.state()).isEqualTo(GazetteRequestState.Preparing);
        assertThat(row.recipientEmail()).isEqualTo("gazette@example.com");
        assertThat(row.recipientRevision()).isEqualTo(1);
        assertThat(row.submittedById()).isEqualTo(SUBJECT);
        assertThat(row.configuration().templateId())
            .isEqualTo(UUID.fromString("20000000-0000-0000-0000-000000000001"));
        assertThat(row.configuration().retentionWeeks()).isEqualTo(4);
        assertThat(batchEvidence(batch)).isEqualTo(before);
    }

    @Test
    void everyThreeSheetVariantFreezesTheThreeSheetTemplate() {
        for (int[] spec : new int[][] {{1, 0}, {0, 1}, {1, 1}}) {
            assertThat(resends.admit(TEAM_LEADER, sentBatch(spec[0], spec[1]), UUID.randomUUID(), 1).resend()
                .configuration().templateId()).isEqualTo(UUID.fromString("20000000-0000-0000-0000-000000000001"));
        }
        assertThat(resends.admit(TEAM_LEADER, sentBatch(Map.of("adult-referred", 1)), UUID.randomUUID(), 1)
            .resend().configuration().templateId())
            .isEqualTo(UUID.fromString("20000000-0000-0000-0000-000000000001"));
    }

    @Test
    void fourSheetBatchFreezesTheFourSheetTemplate() {
        for (Map<String, Integer> kinds : List.of(
            Map.of("adult-referred", 1, "adult-not-referred", 1, "minor-referred", 1, "minor-not-referred", 1),
            Map.of("minor-referred", 1), Map.of("adult-not-referred", 1, "minor-not-referred", 2))) {
            assertThat(resends.admit(TEAM_LEADER, sentBatch(kinds), UUID.randomUUID(), 1).resend()
                .configuration().templateId()).as(kinds.toString())
                .isEqualTo(UUID.fromString("20000000-0000-0000-0000-000000000002"));
        }
    }

    @Test
    void repeatedKeyAnswersTheExistingResendWithNoClaimAndAReusedKeyIsRefused() {
        UUID batch = sentBatch(1, 0);
        UUID key = UUID.randomUUID();
        Admission first = resends.admit(TEAM_LEADER, batch, key, 1);
        Admission repeat = resends.admit(TEAM_LEADER, batch, key, 1);
        assertThat(repeat.claim()).isNull();
        assertThat(repeat.resend().id()).isEqualTo(first.resend().id());
        assertThat(count("SELECT count(*) FROM deedpoll_gazette_resend WHERE batch_id = ?", batch)).isOne();
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, batch, key, 2)))
            .isEqualTo(GazetteRefusal.Code.REQUEST_KEY_REUSED);
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, sentBatch(1, 0), key, 1)))
            .isEqualTo(GazetteRefusal.Code.REQUEST_KEY_REUSED);
        CurrentUser other = CurrentUser.currentUser(List.of(Role.TEAM_LEADER), "Other", "gazette-resend-other");
        assertThat(refusal(() -> resends.admit(other, batch, key, 1)))
            .isEqualTo(GazetteRefusal.Code.REQUEST_KEY_REUSED);
    }

    @Test
    void repeatStillAnswersAfterTheFilesHaveExpiredAndTheResendSettled() {
        UUID batch = sentBatch(1, 0);
        UUID key = UUID.randomUUID();
        Admission first = resends.admit(TEAM_LEADER, batch, key, 1);
        jdbc.update("UPDATE deedpoll_gazette_request_file_content SET expires_at = now() - interval '1 minute' "
            + "WHERE batch_id = ?", batch);
        jdbc.update("UPDATE deedpoll_gazette_resend SET state = 'NotSent', settled_at = now(), "
            + "failure_code = 'PRE_SEND_EXPIRED' WHERE id = ?", first.resend().id());
        assertThat(resends.admit(TEAM_LEADER, batch, key, 1).resend().id()).isEqualTo(first.resend().id());
    }

    @Test
    void refusesACallerWithoutAccessBeforeReadingAnything() {
        UUID batch = sentBatch(1, 0);
        assertThatThrownBy(() -> resends.admit(CASEWORKER, batch, UUID.randomUUID(), 1))
            .isInstanceOf(ForbiddenError.class);
        assertThat(count("SELECT count(*) FROM deedpoll_gazette_resend WHERE batch_id = ?", batch)).isZero();
    }

    @Test
    void refusesAnUnknownBatchAndAnyBatchThatIsNotSent() {
        assertThatThrownBy(() -> resends.admit(TEAM_LEADER, UUID.randomUUID(), UUID.randomUUID(), 1))
            .isInstanceOf(NotFoundError.class);
        for (String state : List.of("Preparing", "Sending", "NotSent", "Uncertain")) {
            UUID batch = sentBatch(1, 0);
            jdbc.execute("ALTER TABLE deedpoll_gazette_request DISABLE TRIGGER USER");
            try {
                forceState(batch, state);
            } finally {
                jdbc.execute("ALTER TABLE deedpoll_gazette_request ENABLE TRIGGER USER");
            }
            assertThat(refusal(() -> resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1)))
                .as(state).isEqualTo(GazetteRefusal.Code.BATCH_NOT_SENT);
        }
    }

    @Test
    void refusesWhenTheFilesAreExpiredDeletedOrWereNeverStored() {
        UUID expired = sentBatch(1, 0);
        jdbc.update("UPDATE deedpoll_gazette_request_file_content SET expires_at = now() - interval '1 minute' "
            + "WHERE batch_id = ?", expired);
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, expired, UUID.randomUUID(), 1)))
            .isEqualTo(GazetteRefusal.Code.FILES_UNAVAILABLE);
        UUID swept = sentBatch(1, 0);
        jdbc.update("DELETE FROM deedpoll_gazette_request_file_content WHERE batch_id = ?", swept);
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, swept, UUID.randomUUID(), 1)))
            .isEqualTo(GazetteRefusal.Code.FILES_UNAVAILABLE);
        UUID partial = sentBatch(1, 1);
        jdbc.update("DELETE FROM deedpoll_gazette_request_file_content "
            + "WHERE batch_id = ? AND kind = 'minors'", partial);
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, partial, UUID.randomUUID(), 1)))
            .isEqualTo(GazetteRefusal.Code.FILES_UNAVAILABLE);
    }

    @Test
    void legacyBatchWithOldKindsIsRefused() {
        UUID legacy = sentBatch(1, 0);
        jdbc.update("UPDATE deedpoll_gazette_request_case SET kind = 'adult' WHERE batch_id = ?", legacy);
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, legacy, UUID.randomUUID(), 1)))
            .isEqualTo(GazetteRefusal.Code.FILES_UNAVAILABLE);
    }

    @Test
    void legacyFilesAndAMixOfLayoutsAreRefusedAndAdmitNothing() {
        for (Map<String, Integer> kinds : List.of(Map.of("adult", 1, "minor", 1), Map.of("minor", 1),
            Map.of("minors", 1, "minor-referred", 1), Map.of("adult-not-referred", 1, "minor", 1))) {
            UUID batch = sentBatch(kinds);
            assertThat(refusal(() -> resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1)))
                .as(kinds.toString()).isEqualTo(GazetteRefusal.Code.FILES_UNAVAILABLE);
            assertThat(count("SELECT count(*) FROM deedpoll_gazette_resend WHERE batch_id = ?", batch)).isZero();
        }
    }

    @Test
    void batchKnownOnlyToV31HistoryHasNoFilesRatherThanNoExistence() {
        UUID legacy = UUID.randomUUID();
        jdbc.update("INSERT INTO deedpoll_gazette_notice_batch VALUES (?, now(), ?, 'Legacy', ?, 0)",
            legacy, SUBJECT, UUID.randomUUID());
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, legacy, UUID.randomUUID(), 1)))
            .isEqualTo(GazetteRefusal.Code.FILES_UNAVAILABLE);
    }

    @Test
    void refusesAChangedOrMissingRecipientAndSendsNothing() {
        UUID batch = sentBatch(1, 0);
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 2)))
            .isEqualTo(GazetteRefusal.Code.RECIPIENT_CHANGED);
        setRecipient("changed@example.com", 2);
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1)))
            .isEqualTo(GazetteRefusal.Code.RECIPIENT_CHANGED);
        assertThat(resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 2).resend().recipientEmail())
            .isEqualTo("changed@example.com");
        UUID second = sentBatch(1, 0);
        jdbc.update("UPDATE deedpoll_gazette_settings SET recipient_email = NULL, revision = 0, updated_at = NULL, "
            + "updated_by_id = NULL, updated_by_name = NULL WHERE id = 1");
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, second, UUID.randomUUID(), 0)))
            .isEqualTo(GazetteRefusal.Code.RECIPIENT_NOT_CONFIGURED);
        assertThat(count("SELECT count(*) FROM deedpoll_gazette_resend WHERE batch_id = ?", second)).isZero();
    }

    @Test
    void liveResendBlocksAnotherUntilItSettlesThenAnotherIsAdmitted() {
        UUID batch = sentBatch(1, 0);
        Admission first = resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1);
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1)))
            .isEqualTo(GazetteRefusal.Code.RESEND_IN_PROGRESS);
        jdbc.update("UPDATE deedpoll_gazette_resend SET state = 'NotSent', settled_at = now(), "
            + "failure_code = 'PRE_SEND_EXPIRED' WHERE id = ?", first.resend().id());
        assertThat(resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1).claim()).isNotNull();
        assertThat(count("SELECT count(*) FROM deedpoll_gazette_resend WHERE batch_id = ?", batch)).isEqualTo(2);
    }

    @Test
    void twoConcurrentAdmissionsOfOneBatchHaveOneWinnerAndOneInProgress() throws Exception {
        UUID batch = sentBatch(1, 0);
        List<String> outcomes = race(() -> outcome(batch), () -> outcome(batch));
        assertThat(outcomes).containsExactlyInAnyOrder("admitted", GazetteRefusal.Code.RESEND_IN_PROGRESS.name());
        assertThat(count("SELECT count(*) FROM deedpoll_gazette_resend WHERE batch_id = ?", batch)).isOne();
    }

    @Test
    void theAdmissionWillNotJoinACallerTransaction() {
        UUID batch = sentBatch(1, 0);
        assertThatThrownBy(() -> new TransactionTemplate(transactions).execute(
            status -> resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1)))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theDatabaseRefusesASecondLiveResendAndAnInvalidState() {
        UUID batch = sentBatch(1, 0);
        resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1);
        assertThatThrownBy(() -> insertResend(batch, "Sending")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> insertResend(batch, "Sent")).isInstanceOf(DataAccessException.class);
    }

    @Test
    void bothGazetteRolesReadTheSavedRecipientAndRevision() {
        UUID batch = sentBatch(1, 0);
        CurrentUser manager = CurrentUser.currentUser(List.of(Role.DELIVERY_MANAGER), "Manager", "gazette-resend-dm");
        for (CurrentUser caller : List.of(TEAM_LEADER, manager)) {
            GazetteResendRecipient recipient = statuses.recipient(caller, batch);
            assertThat(recipient.recipientEmail()).isEqualTo("gazette@example.com");
            assertThat(recipient.recipientRevision()).isEqualTo(1);
        }
    }

    @Test
    void recipientReadRefusesACallerWithoutAccessAndAnUnknownBatch() {
        UUID batch = sentBatch(1, 0);
        assertThatThrownBy(() -> statuses.recipient(CASEWORKER, batch)).isInstanceOf(ForbiddenError.class);
        assertThatThrownBy(() -> statuses.recipient(CASEWORKER, UUID.randomUUID()))
            .isInstanceOf(ForbiddenError.class);
        assertThatThrownBy(() -> statuses.recipient(TEAM_LEADER, UUID.randomUUID()))
            .isInstanceOf(NotFoundError.class).hasMessage("Gazette batch not found");
    }

    @Test
    void recipientReadAnswersForALegacyBatchAndWithNoSavedRecipient() {
        UUID legacy = UUID.randomUUID();
        jdbc.update("INSERT INTO deedpoll_gazette_notice_batch VALUES (?, now(), ?, 'Legacy', ?, 0)",
            legacy, SUBJECT, UUID.randomUUID());
        assertThat(statuses.recipient(TEAM_LEADER, legacy).recipientEmail()).isEqualTo("gazette@example.com");
        jdbc.update("UPDATE deedpoll_gazette_settings SET recipient_email = NULL, revision = 0, updated_at = NULL, "
            + "updated_by_id = NULL, updated_by_name = NULL WHERE id = 1");
        GazetteResendRecipient none = statuses.recipient(TEAM_LEADER, legacy);
        assertThat(none.recipientEmail()).isNull();
        assertThat(none.recipientRevision()).isZero();
    }

    @Test
    void theRevisionReadIsTheOneAdmissionComparesAndMovesWithTheSettings() {
        UUID batch = sentBatch(1, 0);
        int seen = statuses.recipient(TEAM_LEADER, batch).recipientRevision();
        setRecipient("changed@example.com", 2);
        GazetteResendRecipient after = statuses.recipient(TEAM_LEADER, batch);
        assertThat(after.recipientRevision()).isEqualTo(2).isNotEqualTo(seen);
        assertThat(refusal(() -> resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), seen)))
            .isEqualTo(GazetteRefusal.Code.RECIPIENT_CHANGED);
        assertThat(resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), after.recipientRevision())
            .resend().recipientEmail()).isEqualTo("changed@example.com");
    }

    private void insertResend(UUID batch, String state) {
        jdbc.update("""
            INSERT INTO deedpoll_gazette_resend (id, batch_id, request_id, payload_hash, submitted_by_id,
                submitted_by_name, submitted_at, recipient_email, recipient_revision, template_id, reply_to_id,
                retention_weeks, owner, lease_until, state, send_started_at)
            VALUES (?, ?, ?, repeat('a', 64), ?, 'Fixture', now(), 'g@example.com', 1, ?, ?, 4, ?,
                now() + interval '5 minutes', ?, now())
            """, UUID.randomUUID(), batch, UUID.randomUUID(), SUBJECT, UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), state);
    }

    private String outcome(UUID batch) {
        try {
            resends.admit(TEAM_LEADER, batch, UUID.randomUUID(), 1);
            return "admitted";
        } catch (GazetteRefusal refused) {
            return refused.code().name();
        }
    }

    private static GazetteRefusal.Code refusal(Runnable action) {
        try {
            action.run();
        } catch (GazetteRefusal refused) {
            return refused.code();
        }
        throw new AssertionError("Expected a refusal");
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private void setRecipient(String email, int revision) {
        jdbc.update("""
            UPDATE deedpoll_gazette_settings SET recipient_email = ?, revision = ?,
                updated_at = now(), updated_by_id = 'fixture', updated_by_name = 'Fixture' WHERE id = 1
            """, email, revision);
    }

    private void forceState(UUID batch, String state) {
        switch (state) {
            case "Preparing" -> jdbc.update("""
                UPDATE deedpoll_gazette_request SET state = 'Preparing', send_started_at = null, settled_at = null,
                    provider_notification_id = null, template_version = null WHERE id = ?
                """, batch);
            case "Sending" -> jdbc.update("""
                UPDATE deedpoll_gazette_request SET state = 'Sending', settled_at = null,
                    provider_notification_id = null, template_version = null WHERE id = ?
                """, batch);
            case "NotSent" -> jdbc.update("""
                UPDATE deedpoll_gazette_request SET state = 'NotSent', failure_code = 'PROVIDER_REFUSED',
                    provider_notification_id = null, template_version = null WHERE id = ?
                """, batch);
            default -> jdbc.update("""
                UPDATE deedpoll_gazette_request SET state = 'Uncertain', failure_code = 'SEND_OUTCOME_UNKNOWN',
                    provider_notification_id = null, template_version = null WHERE id = ?
                """, batch);
        }
    }

    /**
     * Everything a resend must never write: the batch row, reservations, V31 history, files and each case's date.
     */
    private Map<String, Object> batchEvidence(UUID batch) {
        return Map.of(
            "request", jdbc.queryForList("SELECT * FROM deedpoll_gazette_request WHERE id = ?", batch),
            "members", jdbc.queryForList("SELECT * FROM deedpoll_gazette_request_case WHERE batch_id = ?", batch),
            "history", jdbc.queryForList("SELECT * FROM deedpoll_gazette_notice_batch WHERE id = ?", batch),
            "historyCases",
            jdbc.queryForList("SELECT * FROM deedpoll_gazette_notice_batch_case WHERE batch_id = ?", batch),
            "reservations",
            jdbc.queryForList("SELECT * FROM deedpoll_gazette_reservation WHERE sent_batch_id = ?", batch),
            "files", jdbc.queryForList("SELECT * FROM deedpoll_gazette_request_file WHERE batch_id = ?", batch),
            "dates", jdbc.queryForList("SELECT id, \"dateNoticeSentToLondonGazette\", \"modifiedOn\" "
                + "FROM deedpoll_deedpoll WHERE id IN (SELECT deed_poll_id FROM deedpoll_gazette_request_case "
                + "WHERE batch_id = ?) ORDER BY id", batch));
    }

    /** A Sent batch as the send path leaves it: request, members, files and their bytes, V31 history, reservations. */
    /**
     * A new-style (three-sheet) batch: adults not referred and minors.
     */
    private UUID sentBatch(int adults, int minors) {
        Map<String, Integer> kinds = new java.util.LinkedHashMap<>();
        kinds.put("adult-not-referred", adults);
        kinds.put("minors", minors);
        return sentBatch(kinds);
    }

    /**
     * A Sent batch whose stored files are exactly {@code kinds} (an empty count stores no file).
     */
    private UUID sentBatch(Map<String, Integer> kinds) {
        int adults = kinds.entrySet().stream().filter(kind -> kind.getKey().startsWith("adult"))
            .mapToInt(Map.Entry::getValue).sum();
        int minors = kinds.values().stream().mapToInt(Integer::intValue).sum() - adults;
        UUID batch = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO deedpoll_gazette_request (id, request_id, payload_hash, selection_fingerprint,
                submitted_by_id, submitted_by_name, submitted_at, recipient_email, recipient_revision, adult_count,
                minor_count, template_id, reply_to_id, retention_weeks, confirm_email, owner, lease_until, state,
                send_started_at, settled_at, provider_notification_id, template_version)
            VALUES (?, ?, repeat('a', 64), 'f', ?, 'Sender', now() - interval '2 days', 'old@example.com', 1, ?, ?,
                ?, ?, 4, true, ?, now() - interval '2 days' + interval '5 minutes', 'Sent',
                now() - interval '2 days', now() - interval '2 days', ?, 1)
            """, batch, UUID.randomUUID(), SUBJECT, adults, minors, UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID());
        jdbc.update("INSERT INTO deedpoll_gazette_notice_batch "
            + "VALUES (?, now() - interval '2 days', ?, 'Sender', ?, ?)",
            batch, SUBJECT, UUID.randomUUID(), adults + minors);
        kinds.forEach((kind, count) -> addKind(batch, kind, count));
        return batch;
    }

    private void addKind(UUID batch, String kind, int count) {
        if (count == 0) {
            return;
        }
        for (int index = 0; index < count; index++) {
            String id = UUID.randomUUID().toString();
            fixtureCases.add(id);
            jdbc.update("""
                INSERT INTO deedpoll_deedpoll (id, "modifiedOn", type, state, "dateEnroled", "displayReference",
                    "dateNoticeSentToLondonGazette")
                VALUES (?, now(), ?::"DeedPollType", 'Enroled', '2026-01-01', ?, now() - interval '2 days')
                """, id, kind.startsWith("adult") ? "Adult" : "Minor", "reference-" + id);
            jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, ?, ?, ?)",
                batch, id, "reference-" + id, kind);
            jdbc.update("INSERT INTO deedpoll_gazette_notice_batch_case VALUES (?, ?, ?)",
                batch, id, "reference-" + id);
            jdbc.update("INSERT INTO deedpoll_gazette_reservation (deed_poll_id, sent_batch_id) VALUES (?, ?)",
                id, batch);
        }
        byte[] bytes = ("workbook-" + batch + "-" + kind).getBytes(StandardCharsets.UTF_8);
        String hash;
        try {
            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        jdbc.update("INSERT INTO deedpoll_gazette_request_file VALUES (?, ?, ?, ?, ?, ?)",
            batch, kind, "gazette-" + kind + ".xlsx", count, bytes.length, hash);
        jdbc.update("INSERT INTO deedpoll_gazette_request_file_content "
            + "VALUES (?, ?, ?, ?, now() + interval '88 days')", batch, kind, bytes, hash);
    }

    private static <T> List<T> race(Callable<T> first, Callable<T> second) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : List.of(first, second)) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            ready.await();
            go.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
