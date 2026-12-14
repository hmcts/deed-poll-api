package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The record that a citizen's draft became a case (V62's {@code deedpoll_citizen_submission}). Plain JDBC, joining the
 * submit's transaction. Every read is scoped to the owner, so another citizen's draft id finds nothing.
 */
@Repository
public class CitizenSubmissionRepository {

    private final JdbcTemplate jdbc;

    public CitizenSubmissionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** What a replayed submit answers: the case's display reference. */
    public record Submission(String reference, String deedPollId) {
    }

    /** The payment evidence stored with the submission. */
    public record Payment(String reference, long amountPence, String currency, Instant takenAt, boolean standIn) {
    }

    public Optional<Submission> find(UUID draftId, String ownerUid) {
        return jdbc.query("SELECT reference, deed_poll_id FROM deedpoll_citizen_submission "
                + "WHERE draft_id = ? AND owner_uid = ?",
            (rs, i) -> new Submission(rs.getString("reference"), rs.getString("deed_poll_id")), draftId, ownerUid)
            .stream().findFirst();
    }

    public boolean paymentUsed(String paymentReference) {
        Integer count = jdbc.queryForObject(
            "SELECT count(*) FROM deedpoll_citizen_submission WHERE payment_reference = ?", Integer.class,
            paymentReference);
        return count != null && count > 0;
    }

    /**
     * Whether a citizen's submission created this case, which makes it an online case (ADR-0015 in
     * deed-poll-documentation). One lookup on V62's unique {@code deed_poll_id}; joins the caller's transaction.
     */
    public boolean submittedOnline(String deedPollId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM deedpoll_citizen_submission WHERE deed_poll_id = ?)", Boolean.class,
            deedPollId));
    }

    /**
     * Records the submission, unless its payment reference is already another case's.
     *
     * @return false when the payment reference was already used; nothing is written then, and the caller rolls back
     */
    public boolean insert(UUID draftId, String ownerUid, String deedPollId, String reference, Payment payment) {
        return jdbc.update("""
            INSERT INTO deedpoll_citizen_submission
                (draft_id, owner_uid, deed_poll_id, reference, payment_reference, payment_amount_pence,
                 payment_currency, payment_taken_at, payment_stand_in)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (payment_reference) DO NOTHING
            """, draftId, ownerUid, deedPollId, reference, payment.reference(), payment.amountPence(),
            payment.currency(), Timestamp.from(payment.takenAt()), payment.standIn()) > 0;
    }
}
