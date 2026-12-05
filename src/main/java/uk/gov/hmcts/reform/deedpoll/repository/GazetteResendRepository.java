package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteBatchStatus;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteDeliveryConfiguration;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteRequestState;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteResend;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteResendStatus;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GeneratedGazetteSpreadsheet;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Writes participate in the resend service's short transactions; no method calls a remote service. */
@Repository
public class GazetteResendRepository {
    private static final String READ = "SELECT * FROM deedpoll_gazette_resend WHERE id = ?";
    private static final RowMapper<GazetteResend> ROW = (row, index) -> new GazetteResend(
        row.getObject("id", UUID.class), row.getObject("batch_id", UUID.class),
        row.getObject("request_id", UUID.class), row.getString("payload_hash"),
        row.getString("submitted_by_id"), row.getString("submitted_by_name"),
        row.getObject("submitted_at", LocalDateTime.class), row.getString("recipient_email"),
        row.getInt("recipient_revision"),
        new GazetteDeliveryConfiguration(row.getObject("template_id", UUID.class),
            row.getObject("reply_to_id", UUID.class), row.getInt("retention_weeks")),
        row.getObject("owner", UUID.class), row.getObject("lease_until", LocalDateTime.class),
        GazetteRequestState.valueOf(row.getString("state")), row.getObject("send_started_at", LocalDateTime.class),
        row.getObject("provider_notification_id", UUID.class), row.getObject("template_version", Integer.class));

    private final JdbcTemplate jdbc;

    public GazetteResendRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Same-key races wait here; a separate namespace from the send's key lock. */
    public void lockKey(UUID key) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtext('gazette-resend'), hashtext(?))",
            (row, index) -> Boolean.TRUE, key.toString());
    }

    public Optional<GazetteResend> byKey(UUID key) {
        return jdbc.query("SELECT * FROM deedpoll_gazette_resend WHERE request_id = ?", ROW, key).stream().findFirst();
    }

    public Optional<GazetteResend> read(UUID id, boolean lock) {
        return jdbc.query(lock ? READ + " FOR UPDATE" : READ, ROW, id).stream().findFirst();
    }

    /** The batch's resends, newest first. */
    public List<GazetteResend> forBatch(UUID batch) {
        return jdbc.query("SELECT * FROM deedpoll_gazette_resend WHERE batch_id = ? "
            + "ORDER BY submitted_at DESC, id", ROW, batch);
    }

    public boolean batchExists(UUID batch) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM deedpoll_gazette_request WHERE id = ?)", Boolean.class, batch));
    }

    /**
     * Public facts of a batch's resends, newest first; one resend when {@code resend} is given.
     */
    public List<GazetteResendStatus> statuses(UUID batch, UUID resend) {
        return jdbc.query("""
            SELECT id, state, submitted_at, submitted_by_name, recipient_email,
                CASE WHEN state = 'Sent' THEN settled_at END AS sent_at, failure_code
            FROM deedpoll_gazette_resend
            WHERE batch_id = ? AND (?::uuid IS NULL OR id = ?::uuid)
            ORDER BY submitted_at DESC, id
            """, (row, index) -> new GazetteResendStatus(row.getObject("id", UUID.class),
            GazetteRequestState.valueOf(row.getString("state")), row.getObject("submitted_at", LocalDateTime.class),
            row.getString("submitted_by_name"), row.getString("recipient_email"),
            row.getObject("sent_at", LocalDateTime.class), row.getString("failure_code") == null ? null
                : GazetteBatchStatus.FailureCode.valueOf(row.getString("failure_code"))), batch, resend, resend);
    }

    public boolean live(UUID batch) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM deedpoll_gazette_resend "
            + "WHERE batch_id = ? AND state IN ('Preparing', 'Sending'))", Boolean.class, batch));
    }

    /** How many of the batch's stored workbooks have not expired, whether or not the sweep has reached them. */
    public int heldFiles(UUID batch, LocalDateTime now) {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_gazette_request_file_content "
            + "WHERE batch_id = ? AND expires_at > ?", Integer.class, batch, now);
    }

    public void insert(GazetteResend row) {
        jdbc.update("""
            INSERT INTO deedpoll_gazette_resend
                (id, batch_id, request_id, payload_hash, submitted_by_id, submitted_by_name, submitted_at,
                 recipient_email, recipient_revision, template_id, reply_to_id, retention_weeks, owner, lease_until,
                 state)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'Preparing')
            """, row.id(), row.batchId(), row.requestId(), row.payloadHash(), row.submittedById(),
            row.submittedByName(), row.submittedAt(), row.recipientEmail(), row.recipientRevision(),
            row.configuration().templateId(), row.configuration().replyToId(), row.configuration().retentionWeeks(),
            row.owner(), row.leaseUntil());
    }

    /** The batch's stored workbooks (unexpired only, whether or not the sweep has reached them), in key order. */
    public List<GeneratedGazetteSpreadsheet> storedFiles(UUID batch, LocalDateTime now) {
        return jdbc.query("""
            SELECT f.filename, f.case_count, c.content FROM deedpoll_gazette_request_file f
            JOIN deedpoll_gazette_request_file_content c ON c.batch_id = f.batch_id AND c.kind = f.kind
            WHERE f.batch_id = ? AND c.expires_at > ? ORDER BY f.kind
            """, (row, index) -> new GeneratedGazetteSpreadsheet(row.getString("filename"), row.getInt("case_count"),
            row.getBytes("content")), batch, now);
    }

    /** Candidate read only; expire locks and rechecks each row in its own short transaction. */
    public List<UUID> expired(LocalDateTime now) {
        return jdbc.queryForList("""
            SELECT id FROM deedpoll_gazette_resend
            WHERE state IN ('Preparing', 'Sending') AND lease_until <= ?
            ORDER BY lease_until, id LIMIT 25
            """, UUID.class, now);
    }

    public void start(UUID id, LocalDateTime now) {
        jdbc.update("UPDATE deedpoll_gazette_resend SET state = 'Sending', send_started_at = ? WHERE id = ?", now, id);
    }

    public void finish(UUID id, GazetteRequestState state, String reason, LocalDateTime now) {
        jdbc.update("UPDATE deedpoll_gazette_resend SET state = ?, failure_code = ?, settled_at = ? WHERE id = ?",
            state.name(), reason, now, id);
    }

    public void receipt(UUID id, UUID providerId, Integer version) {
        jdbc.update("UPDATE deedpoll_gazette_resend SET provider_notification_id = ?, template_version = ? "
            + "WHERE id = ?", providerId, version, id);
    }
}
