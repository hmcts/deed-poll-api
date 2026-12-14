package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * V63's {@code deedpoll_citizen_confirmation}: the ledger of the confirmation email a submitted application is owed.
 *
 * <p>As {@link MasterEmailRepository}: every transition after the claim is one conditional statement naming the state
 * it leaves and the owner and attempt it was granted for. The row holds no address, name or reference.
 */
@Repository
public class CitizenConfirmationRepository {

    private static final RowMapper<Row> ROW = (row, index) -> new Row(
        row.getObject("id", UUID.class), row.getString("deed_poll_id"), row.getString("state"),
        row.getInt("attempts"), row.getObject("owner", UUID.class), local(row.getTimestamp("lease_until")),
        local(row.getTimestamp("next_attempt_at")), local(row.getTimestamp("send_started_at")));

    private final JdbcTemplate jdbc;

    public CitizenConfirmationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One ledger row, as delivery reads it.
     */
    public record Row(UUID id, String deedPollId, String state, int attempts, UUID owner, LocalDateTime leaseUntil,
                      LocalDateTime nextAttemptAt, LocalDateTime sendStartedAt) {
    }

    /**
     * The case's one email, unless it already has one.
     *
     * @param state {@code Pending}, or {@code Skipped} for an unprovisioned template
     * @return whether this call wrote it
     */
    public boolean enqueue(UUID id, String deedPollId, String state, LocalDateTime now) {
        return jdbc.update("""
            INSERT INTO deedpoll_citizen_confirmation (id, deed_poll_id, state, created_at, settled_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT (deed_poll_id) DO NOTHING
            """, id, deedPollId, state, now, "Pending".equals(state) ? null : now) == 1;
    }

    /**
     * The Pending rows nobody holds and nothing defers, oldest first.
     */
    public List<UUID> claimable(LocalDateTime now, int limit) {
        return jdbc.queryForList("""
            SELECT id FROM deedpoll_citizen_confirmation
             WHERE state = 'Pending' AND (lease_until IS NULL OR lease_until <= ?)
               AND (next_attempt_at IS NULL OR next_attempt_at <= ?)
             ORDER BY created_at, id
             LIMIT ?
            """, UUID.class, now, now, limit);
    }

    /**
     * The row, locked until the caller's transaction ends.
     */
    public Optional<Row> lock(UUID id) {
        return jdbc.query("SELECT * FROM deedpoll_citizen_confirmation WHERE id = ? FOR UPDATE", ROW, id)
            .stream().findFirst();
    }

    /**
     * Takes a Pending row for {@code owner}, counting the attempt.
     */
    public boolean claim(UUID id, UUID owner, LocalDateTime leaseUntil) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_confirmation SET owner = ?, lease_until = ?, attempts = attempts + 1
             WHERE id = ? AND state = 'Pending'
            """, owner, leaseUntil, id) == 1;
    }

    /**
     * Commits send authority for an unexpired claim of this attempt.
     */
    public boolean startSend(UUID id, UUID owner, int attempt, LocalDateTime now) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_confirmation SET state = 'Sending', send_started_at = ?
             WHERE id = ? AND state = 'Pending' AND owner = ? AND attempts = ? AND lease_until > ?
               AND send_started_at IS NULL
            """, now, id, owner, attempt, now) == 1;
    }

    /**
     * Notify accepted it.
     */
    public boolean sent(UUID id, UUID owner, int attempt, UUID notifyId, LocalDateTime now) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_confirmation SET state = 'Sent', notify_id = ?, failure = NULL, owner = NULL,
                lease_until = NULL, next_attempt_at = NULL, settled_at = ?
             WHERE id = ? AND state = 'Sending' AND owner = ? AND attempts = ?
            """, notifyId, now, id, owner, attempt) == 1;
    }

    /**
     * Terminal for this claim: {@code Failed} or {@code Skipped}. The send's start is kept as evidence.
     */
    public boolean settle(UUID id, UUID owner, int attempt, String state, String failure, LocalDateTime now) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_confirmation SET state = ?, failure = ?, owner = NULL, lease_until = NULL,
                next_attempt_at = NULL, settled_at = ?
             WHERE id = ? AND state IN ('Pending', 'Sending') AND owner = ? AND attempts = ?
            """, state, failure, now, id, owner, attempt) == 1;
    }

    /**
     * Back to Pending after a known temporary refusal, or a preparation that failed before anything was sent.
     */
    public boolean retryLater(UUID id, UUID owner, int attempt, String failure, LocalDateTime nextAttemptAt) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_confirmation SET state = 'Pending', failure = ?, owner = NULL,
                lease_until = NULL, send_started_at = NULL, next_attempt_at = ?
             WHERE id = ? AND state IN ('Pending', 'Sending') AND owner = ? AND attempts = ?
            """, failure, nextAttemptAt, id, owner, attempt) == 1;
    }

    /**
     * Terminal for a locked row the claim refuses.
     */
    public void fail(UUID id, String state, String failure, LocalDateTime now) {
        jdbc.update("""
            UPDATE deedpoll_citizen_confirmation SET state = ?, failure = ?, owner = NULL, lease_until = NULL,
                next_attempt_at = NULL, settled_at = ?
             WHERE id = ?
            """, state, failure, now, id);
    }

    /**
     * {@code Sending} rows whose claim expired: the call may have reached Notify, so never sent again.
     */
    public int failAbandoned(String failure, LocalDateTime now) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_confirmation SET state = 'Failed', failure = ?, owner = NULL,
                lease_until = NULL, settled_at = ?
             WHERE state = 'Sending' AND lease_until <= ?
            """, failure, now, now);
    }

    private static LocalDateTime local(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
