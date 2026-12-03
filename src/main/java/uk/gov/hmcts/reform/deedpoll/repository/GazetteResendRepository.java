package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteDeliveryConfiguration;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteRequestState;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteResend;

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
}
