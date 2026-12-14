package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A citizen's GOV.UK Pay payments (V65's {@code deedpoll_citizen_payment}). Plain JDBC; each statement commits on its
 * own unless a caller's transaction is active. Every read is scoped to the owner and the draft, so another citizen's
 * draft id finds nothing.
 *
 * <p>A row starts as a {@link #CREATING} claim, committed before GOV.UK Pay is called, and V65's partial unique index
 * allows one per draft: that is what keeps one create per draft in flight. {@link #bind} gives the claim GOV.UK Pay's
 * id; {@link #abandon} marks a claim whose create failed {@link #NOT_CREATED}. Rows are never deleted here.
 */
@Repository
public class CitizenPaymentRepository {

    /** A claim whose create has not yet answered. */
    public static final String CREATING = "creating";

    /** A claim whose create failed, or whose pod stopped before it answered; it holds no GOV.UK Pay id. */
    public static final String NOT_CREATED = "not_created";

    private final JdbcTemplate jdbc;

    public CitizenPaymentRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One payment row. {@link #toString()} names neither the reference nor the whole GOV.UK Pay id.
     *
     * @param govukPaymentId null while the row is a claim, or a claim that was never created
     * @param status         {@link #CREATING}, {@link #NOT_CREATED} or GOV.UK Pay's status as last seen
     */
    public record PaymentRow(UUID id, String reference, String govukPaymentId, int amountPence, String status,
                             Instant createdAt) {

        /**
         * Whether GOV.UK Pay's answer is for this payment: its id and its reference both match. Another payment's
         * answer is never accepted.
         */
        public boolean answeredBy(String paymentId, String paymentReference) {
            return govukPaymentId != null && govukPaymentId.equals(paymentId) && reference.equals(paymentReference);
        }

        @Override
        public String toString() {
            return "PaymentRow[id=" + id + ", status=" + status + "]";
        }
    }

    /**
     * The draft's newest row that is a claim or a created payment; never a {@link #NOT_CREATED} one.
     */
    public Optional<PaymentRow> latest(UUID draftId, String ownerUid) {
        return jdbc.query("""
            SELECT id, reference, govuk_payment_id, amount_pence, status, created_at FROM deedpoll_citizen_payment
             WHERE draft_id = ? AND owner_uid = ? AND status <> 'not_created'
             ORDER BY created_at DESC, id DESC LIMIT 1
            """, CitizenPaymentRepository::row, draftId, ownerUid).stream().findFirst();
    }

    /**
     * The draft's newest payment that GOV.UK Pay created (it has an id): what {@code GovUkPayPaymentGate} asks GOV.UK
     * Pay about. A claim still in flight, or one never created, is not a payment.
     */
    public Optional<PaymentRow> latestCreated(UUID draftId, String ownerUid) {
        return jdbc.query("""
            SELECT id, reference, govuk_payment_id, amount_pence, status, created_at FROM deedpoll_citizen_payment
             WHERE draft_id = ? AND owner_uid = ? AND govuk_payment_id IS NOT NULL
             ORDER BY created_at DESC, id DESC LIMIT 1
            """, CitizenPaymentRepository::row, draftId, ownerUid).stream().findFirst();
    }

    /**
     * Created payments whose last seen status is not final, for drafts that are past their expiry and not submitted:
     * the payments draft expiry asks GOV.UK Pay about, so a draft whose payment has since ended unpaid can be deleted.
     * Least recently asked first ({@code updated_at} moves on every ask, whatever the answer), at most {@code limit},
     * so payments that keep answering the same way cannot hold the head of the queue.
     */
    public List<PaymentRow> unsettledForExpiredDrafts(int limit) {
        return jdbc.query("""
            SELECT p.id, p.reference, p.govuk_payment_id, p.amount_pence, p.status, p.created_at
              FROM deedpoll_citizen_payment p
              JOIN deedpoll_citizen_application a ON a.id = p.draft_id AND a.owner_uid = p.owner_uid
             WHERE a.expires_at <= now() AND a.submitted_at IS NULL AND p.govuk_payment_id IS NOT NULL
               AND p.status IN ('created', 'started', 'submitted', 'capturable', 'unknown')
             ORDER BY p.updated_at, p.id LIMIT ?
            """, CitizenPaymentRepository::row, limit);
    }

    /**
     * Marks every draft's claims older than {@code seconds} {@link #NOT_CREATED}: their create can no longer be
     * answered, and the citizen was never given anywhere to pay. Called by a start and by draft expiry, because a
     * claim whose pod stopped would otherwise hold an expired draft for ever.
     */
    public int abandonStaleClaims(long seconds) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_payment SET status = 'not_created', updated_at = now()
             WHERE status = 'creating' AND created_at < now() - make_interval(secs => ?)
            """, seconds);
    }

    /**
     * Claims the draft's one create, only while the draft is still the owner's, unexpired and unsubmitted, and holds
     * no payment that has not ended unpaid: a start that read the draft before another start's create was bound, or
     * before the draft was deleted, expired or submitted, must not create a payment. V65's partial unique index covers
     * the claims in flight; this condition covers the payments already created and the draft itself. The draft is
     * read {@code FOR SHARE}, so a claim waits for a delete or submit that holds the row and then re-reads it: without
     * the lock the claim could read the draft as it was before that delete or submit committed, and create a payment
     * page for a draft that no longer exists or has already been submitted. The draft must also still be at
     * {@code revision}, the one the start checked: a save that commits between that check and this claim changes the
     * revision, so answers nobody checked are never charged for; a save after the claim waits on the share lock.
     *
     * @return false when the draft is gone, has been saved since {@code revision}, or already has a claim in flight or
     *     a live payment; nothing is written then
     */
    public boolean claim(UUID id, String ownerUid, UUID draftId, int revision, String reference, int amountPence) {
        return jdbc.update("""
            INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, reference, amount_pence, status)
            SELECT ?, ?, ?, ?, ?, 'creating'
             WHERE EXISTS (SELECT 1 FROM deedpoll_citizen_application a
                 WHERE a.id = ? AND a.owner_uid = ? AND a.expires_at > now() AND a.submitted_at IS NULL
                   AND a.revision = ?
                 FOR SHARE)
               AND NOT EXISTS (SELECT 1 FROM deedpoll_citizen_payment p
                 WHERE p.draft_id = ? AND p.status NOT IN ('not_created', 'failed', 'cancelled', 'error'))
            ON CONFLICT DO NOTHING
            """, id, ownerUid, draftId, reference, amountPence, draftId, ownerUid, revision, draftId) > 0;
    }

    /**
     * Gives a claim GOV.UK Pay's id and first status.
     *
     * @return false when the row is no longer a claim (it was abandoned as stale)
     */
    public boolean bind(UUID id, String govukPaymentId, String status) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_payment SET govuk_payment_id = ?, status = ?, updated_at = now()
             WHERE id = ? AND status = 'creating'
            """, govukPaymentId, status, id) > 0;
    }

    /**
     * Marks a claim whose create failed {@link #NOT_CREATED}; a row that is no longer a claim is left alone.
     */
    public void abandon(UUID id) {
        jdbc.update("""
            UPDATE deedpoll_citizen_payment SET status = 'not_created', updated_at = now()
             WHERE id = ? AND status = 'creating'
            """, id);
    }

    /**
     * Records the status GOV.UK Pay last reported for a created payment, and that it was asked now. A convenience,
     * never evidence.
     */
    public void recordStatus(UUID id, String status) {
        jdbc.update("""
            UPDATE deedpoll_citizen_payment SET status = ?, updated_at = now()
             WHERE id = ? AND govuk_payment_id IS NOT NULL
            """, status, id);
    }

    /** Records that GOV.UK Pay was asked about a created payment now, when its answer could not be used. */
    public void markAsked(UUID id) {
        jdbc.update("""
            UPDATE deedpoll_citizen_payment SET updated_at = now() WHERE id = ? AND govuk_payment_id IS NOT NULL
            """, id);
    }

    private static PaymentRow row(ResultSet rs, int i) throws SQLException {
        return new PaymentRow(rs.getObject("id", UUID.class), rs.getString("reference"),
            rs.getString("govuk_payment_id"), rs.getInt("amount_pence"), rs.getString("status"),
            rs.getTimestamp("created_at").toInstant());
    }
}
