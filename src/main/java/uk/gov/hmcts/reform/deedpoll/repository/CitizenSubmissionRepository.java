package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.reform.deedpoll.entity.DeletionFenceSql;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollState;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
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

    /** The most submitted applications one dashboard answer lists (plan 20261214, decision 8). */
    public static final int MAX_LISTED = 100;

    /**
     * One of a citizen's submitted applications, with the few case fields its dashboard line is built from. Nothing
     * else of the case is read. {@code startedAt} is the draft's creation, null once the draft has expired.
     * {@code dateReceived} and {@code signatureReceivedDate} are the case's step start dates, as calendar days (the
     * day K2 counts from), for the usual-step timing (plan 20261214-citizen-4a, decision 4).
     */
    public record Listed(UUID draftId, String reference, Instant submittedAt, Instant startedAt, DeedPollState state,
                         LocalDateTime awaitingConfirmationSince, DeedPollType type, String newForename,
                         String newMiddleName, String newSurname, LocalDate dateReceived,
                         LocalDate signatureReceivedDate) {

        @Override
        public String toString() {
            return "Listed[draftId=" + draftId + "]";
        }
    }

    /**
     * The owner's submitted applications whose case is live and named by no deletion request (the fence: a pending
     * deletion hides the application until it is restored, and a deleted case's row has cascaded away). Newest first,
     * at most {@link #MAX_LISTED}, in one statement.
     */
    public List<Listed> listed(String ownerUid) {
        return jdbc.query("""
            SELECT s.draft_id, s.reference, s.submitted_at, a.created_at AS started_at, d."state"::text AS state,
                   d."awaitingConfirmationSince" AS awaiting, d."type"::text AS type, d."newForename",
                   d."newMiddleName", d."newSurname", d."dateReceived"::date AS date_received,
                   d."signaturerecieveddate"::date AS signature_received
              FROM deedpoll_citizen_submission s
              JOIN deedpoll_deedpoll d ON d.id = s.deed_poll_id
              LEFT JOIN deedpoll_citizen_application a
                ON a.id = s.draft_id AND a.owner_uid = s.owner_uid AND a.expires_at > now()
             WHERE s.owner_uid = ? AND %s
             ORDER BY s.submitted_at DESC, s.draft_id
             LIMIT ?
            """.formatted(DeletionFenceSql.UNFENCED_CASE), (rs, i) -> {
                Timestamp started = rs.getTimestamp("started_at");
                Timestamp awaiting = rs.getTimestamp("awaiting");
                String state = rs.getString("state");
                String type = rs.getString("type");
                Date received = rs.getDate("date_received");
                Date signature = rs.getDate("signature_received");
                return new Listed(rs.getObject("draft_id", UUID.class), rs.getString("reference"),
                    rs.getTimestamp("submitted_at").toInstant(), started == null ? null : started.toInstant(),
                    state == null ? null : DeedPollState.valueOf(state),
                    awaiting == null ? null : awaiting.toLocalDateTime(),
                    type == null ? null : DeedPollType.valueOf(type), rs.getString("newForename"),
                    rs.getString("newMiddleName"), rs.getString("newSurname"),
                    received == null ? null : received.toLocalDate(),
                    signature == null ? null : signature.toLocalDate());
            }, ownerUid, MAX_LISTED);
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
