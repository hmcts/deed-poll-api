package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteDeliveryConfiguration;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteFileEvidence;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteRequest;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteRequestState;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteSettings;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.MasterDecision;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** All writes participate in the ledger's short transaction; no method calls a remote service. */
@Repository
public class GazetteRequestRepository {
    // Compile-time constants, one per variant, so no statement is assembled at runtime.
    private static final String READ = "SELECT * FROM deedpoll_gazette_request WHERE id = ?";
    private static final String READ_FOR_UPDATE = READ + " FOR UPDATE";
    private static final RowMapper<GazetteRequest> ROW = (row, index) -> new GazetteRequest(
        row.getObject("id", UUID.class), row.getObject("request_id", UUID.class), row.getString("payload_hash"),
        row.getString("submitted_by_id"), row.getString("submitted_by_name"),
        row.getObject("submitted_at", LocalDateTime.class), row.getString("recipient_email"),
        row.getInt("recipient_revision"), row.getInt("adult_count"), row.getInt("minor_count"),
        new GazetteDeliveryConfiguration(row.getObject("template_id", UUID.class),
            row.getObject("reply_to_id", UUID.class), row.getInt("retention_weeks")),
        row.getObject("owner", UUID.class), row.getObject("lease_until", LocalDateTime.class),
        GazetteRequestState.valueOf(row.getString("state")), row.getObject("send_started_at", LocalDateTime.class),
        row.getObject("provider_notification_id", UUID.class), row.getObject("template_version", Integer.class));

    private final JdbcTemplate jdbc;

    public GazetteRequestRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Same-key races wait here; hash collisions only serialize unrelated requests. */
    public void lockKey(UUID key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtext('gazette-request'), hashtext(?))",
            (row, index) -> Boolean.TRUE, key.toString());
    }

    public Optional<GazetteRequest> byKey(UUID key) {
        return jdbc.query("SELECT * FROM deedpoll_gazette_request WHERE request_id = ?", ROW, key).stream().findFirst();
    }

    public Optional<GazetteRequest> read(UUID id, boolean lock) {
        return jdbc.query(lock ? READ_FOR_UPDATE : READ, ROW, id).stream().findFirst();
    }

    /** Candidate read only; expire locks and rechecks each row in its own short transaction. */
    public List<UUID> expired(LocalDateTime now) {
        return jdbc.queryForList("""
            SELECT id FROM deedpoll_gazette_request
            WHERE state IN ('Preparing', 'Sending') AND lease_until <= ?
            ORDER BY lease_until, id LIMIT 25
            """, UUID.class, now);
    }

    public boolean legacyKey(UUID key) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM deedpoll_gazette_notice_batch WHERE request_id = ?)", Boolean.class, key));
    }

    /** True when V31 history holds a batch with this id, whether or not a V34 request row does. */
    public boolean legacyBatch(UUID batchId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM deedpoll_gazette_notice_batch WHERE id = ?)", Boolean.class, batchId));
    }

    public GazetteSettings lockSettings() {
        return jdbc.queryForObject("SELECT * FROM deedpoll_gazette_settings WHERE id = 1 FOR SHARE",
            (row, index) -> new GazetteSettings(row.getString("recipient_email"), row.getInt("revision"),
                row.getObject("updated_at", LocalDateTime.class), row.getString("updated_by_name")));
    }

    public boolean lockCase(String id) {
        return !jdbc.query("SELECT id FROM deedpoll_deedpoll WHERE id = ? FOR NO KEY UPDATE",
            (row, index) -> row.getString(1), id).isEmpty();
    }

    /**
     * The ids among these cases that count as referred: the latest directed referral was Approved. Directed means
     * Decided or Closed with a decision; latest is the greatest decisionDate (none is oldest), then the greatest
     * referral id, which is how {@code PublicationDirection} orders them. Only a case with no directed referral
     * at all (a migrated one, whose referral V7 closed with no decision) falls back to its own masterDecision.
     *
     * <p>A plain read, never FOR UPDATE: a referral write locks the referral and then the case, and admission
     * already holds the case lock, so taking a referral lock here would invert that order.
     */
    public Set<String> referred(Collection<DeedPoll> rows) {
        List<String> ids = rows.stream().map(DeedPoll::getId).toList();
        Map<String, Boolean> latestApproved = new HashMap<>();
        if (!ids.isEmpty()) {
            jdbc.query("""
                SELECT DISTINCT ON ("deedPollId") "deedPollId", "decision"::text AS decision
                FROM "deedpoll_referral"
                WHERE "deedPollId" = ANY (?) AND "state" IN ('Decided', 'Closed') AND "decision" IS NOT NULL
                ORDER BY "deedPollId", "decisionDate" DESC NULLS LAST, "id" DESC
                """,
                row -> {
                    latestApproved.put(row.getString("deedPollId"), "Approved".equals(row.getString("decision")));
                }, (Object) ids.toArray(new String[0]));
        }
        Set<String> referred = new HashSet<>();
        for (DeedPoll row : rows) {
            Boolean latest = latestApproved.get(row.getId());
            if (latest != null ? latest : row.getMasterDecision() == MasterDecision.Approved) {
                referred.add(row.getId());
            }
        }
        return referred;
    }

    public boolean reserved(String id) {
        // The legacy read also protects fixtures/imports added after the migration's backfill.
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (SELECT 1 FROM deedpoll_gazette_reservation WHERE deed_poll_id = ?)
                OR EXISTS (SELECT 1 FROM deedpoll_gazette_notice_batch_case WHERE deed_poll_id = ?)
            """, Boolean.class, id, id));
    }

    public void insert(GazetteRequest row, String fingerprint) {
        jdbc.update("""
            INSERT INTO deedpoll_gazette_request
                (id, request_id, payload_hash, selection_fingerprint, submitted_by_id, submitted_by_name,
                 submitted_at, recipient_email, recipient_revision, adult_count, minor_count, template_id,
                 reply_to_id, retention_weeks, confirm_email, owner, lease_until, state)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true, ?, ?, 'Preparing')
            """, row.id(), row.requestId(), row.payloadHash(), fingerprint, row.submittedById(), row.submittedByName(),
            row.submittedAt(), row.recipientEmail(), row.recipientRevision(), row.adultCount(), row.minorCount(),
            row.configuration().templateId(), row.configuration().replyToId(), row.configuration().retentionWeeks(),
            row.owner(), row.leaseUntil());
    }

    public void member(UUID batch, String id, String reference, String kind) {
        jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, ?, ?, ?)", batch, id, reference, kind);
        jdbc.update("INSERT INTO deedpoll_gazette_reservation (deed_poll_id, request_batch_id) VALUES (?, ?)",
            id, batch);
    }

    public List<String> members(UUID batch) {
        return jdbc.queryForList("SELECT deed_poll_id FROM deedpoll_gazette_request_case "
            + "WHERE batch_id = ? ORDER BY deed_poll_id", String.class, batch);
    }

    public void file(UUID batch, GazetteFileEvidence file) {
        jdbc.update("INSERT INTO deedpoll_gazette_request_file VALUES (?, ?, ?, ?, ?, ?)",
            batch, file.kind(), file.filename(), file.caseCount(), file.byteSize(), file.sha256());
    }

    /** Stores the encrypted bytes with the batch's password, which no statement ever updates afterwards. */
    public void fileContent(UUID batch, String kind, byte[] content, String sha256, LocalDateTime expiresAt,
                            String password) {
        jdbc.update("INSERT INTO deedpoll_gazette_request_file_content "
            + "(batch_id, kind, content, sha256, expires_at, file_password) VALUES (?, ?, ?, ?, ?, ?)",
            batch, kind, content, sha256, expiresAt, password);
    }

    /** The batch's stored password; empty when no unexpired file row holds one (a legacy batch, or expired). */
    public Optional<String> storedPassword(UUID batch, LocalDateTime now) {
        return jdbc.query("SELECT file_password FROM deedpoll_gazette_request_file_content "
            + "WHERE batch_id = ? AND expires_at > ? AND file_password IS NOT NULL ORDER BY kind LIMIT 1",
            (row, index) -> row.getString(1), batch, now).stream().findFirst();
    }

    /** The batch's members per stored kind (a group key, or a legacy kind); an empty group has no entry. */
    public Map<String, Integer> groupCounts(UUID batch) {
        Map<String, Integer> counts = new java.util.TreeMap<>();
        jdbc.query("SELECT kind, count(*) AS members FROM deedpoll_gazette_request_case WHERE batch_id = ? "
            + "GROUP BY kind", row -> {
                counts.put(row.getString("kind"), row.getInt("members"));
            }, batch);
        return counts;
    }

    /** The stored workbook, or empty when it was never stored, has expired (swept or not) or the batch is unknown. */
    public Optional<byte[]> storedContent(UUID batch, String kind, LocalDateTime now) {
        return jdbc.query("SELECT content FROM deedpoll_gazette_request_file_content "
            + "WHERE batch_id = ? AND kind = ? AND expires_at > ?",
            (row, index) -> row.getBytes("content"), batch, kind, now).stream().findFirst();
    }

    /**
     * Deletes up to {@code limit} stored workbooks whose period has ended, oldest first. The rows are chosen
     * {@code FOR UPDATE SKIP LOCKED}, so two concurrent runs never take the same row. Must run in a transaction.
     */
    public int deleteExpiredContent(LocalDateTime now, int limit) {
        return jdbc.update("DELETE FROM deedpoll_gazette_request_file_content WHERE (batch_id, kind) IN ("
            + "SELECT batch_id, kind FROM deedpoll_gazette_request_file_content WHERE expires_at <= ? "
            + "ORDER BY expires_at, batch_id, kind LIMIT ? FOR UPDATE SKIP LOCKED)", now, limit);
    }

    public void start(UUID batch, LocalDateTime now) {
        jdbc.update("UPDATE deedpoll_gazette_request SET state = 'Sending', send_started_at = ? WHERE id = ?",
            now, batch);
    }

    public void finish(UUID batch, GazetteRequestState state, String reason, LocalDateTime now) {
        jdbc.update("UPDATE deedpoll_gazette_request SET state = ?, failure_code = ?, settled_at = ? WHERE id = ?",
            state.name(), reason, now, batch);
        if (state == GazetteRequestState.NotSent) {
            jdbc.update("DELETE FROM deedpoll_gazette_reservation WHERE request_batch_id = ?", batch);
        }
    }

    public void receipt(UUID batch, UUID providerId, Integer version) {
        jdbc.update("UPDATE deedpoll_gazette_request SET provider_notification_id = ?, template_version = ? "
            + "WHERE id = ?", providerId, version, batch);
    }

    public void sentEvidence(GazetteRequest row, LocalDateTime now) {
        jdbc.update("INSERT INTO deedpoll_gazette_notice_batch VALUES (?, ?, ?, ?, ?, ?)",
            row.id(), now, row.submittedById(), row.submittedByName(), row.requestId(),
            row.adultCount() + row.minorCount());
        jdbc.update("""
            INSERT INTO deedpoll_gazette_notice_batch_case
            SELECT batch_id, deed_poll_id, reference_number FROM deedpoll_gazette_request_case WHERE batch_id = ?
            """, row.id());
        jdbc.update("""
            UPDATE deedpoll_deedpoll SET "dateNoticeSentToLondonGazette" = ?, "modifiedOn" = ?, "modifiedBy" = ?
            WHERE id IN (SELECT deed_poll_id FROM deedpoll_gazette_request_case WHERE batch_id = ?)
            """, now, now, row.submittedByName(), row.id());
    }
}
