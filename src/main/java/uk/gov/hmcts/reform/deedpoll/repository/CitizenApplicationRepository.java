package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Citizens' draft applications (V57's {@code deedpoll_citizen_application}). Plain JDBC, joining the service's
 * transaction.
 *
 * <p><strong>Every statement is scoped to the owner</strong> and, for a read or write of one draft, to a draft that
 * has not expired ({@code expires_at > now()}): another citizen's id, an expired draft and an id that never existed
 * are all "no row", and the caller cannot tell which. The JSON columns are passed and returned as text.
 */
@Repository
public class CitizenApplicationRepository {

    /**
     * The most live (unsubmitted, unexpired) drafts one citizen may hold: 3 (plan 20261214-citizen-5a, decision 4,
     * Steve), because each may hold up to 140 MB of uploaded files. Submitted applications do not count.
     */
    public static final int MAX_DRAFTS = 3;

    private final JdbcTemplate jdbc;

    public CitizenApplicationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * One draft, its JSON columns as text. {@code citizenship} is null when none was given.
     */
    public record Draft(UUID id, String answers, String progress, String citizenship, int revision, int saveCount,
                        Instant createdAt, Instant updatedAt, Instant expiresAt) {

        @Override
        public String toString() {
            return "Draft[id=" + id + ", revision=" + revision + "]";
        }
    }

    /**
     * One line of a citizen's list of drafts: its dates, the answers its dashboard title and kind come from (each null
     * when absent or not text), whether it may be deleted on its stored payment statuses ({@code NOT HOLDS_MONEY}) and
     * whether its latest payment's stored status is {@code success}. Stored statuses only: a display hint, never
     * evidence of payment.
     */
    public record Summary(UUID id, Instant createdAt, Instant updatedAt, Instant expiresAt, String journeyType,
                          String newForename, String newMiddleName, String newSurname, boolean deletable,
                          boolean paid) {

        @Override
        public String toString() {
            return "Summary[id=" + id + "]";
        }
    }

    /**
     * Serialises one citizen's creates, so the cap holds under concurrency. Released at the transaction's end.
     */
    public void lockOwner(String ownerUid) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {
        }, "citizen-draft:" + ownerUid);
    }

    public int countLive(String ownerUid) {
        Integer count = jdbc.queryForObject(
            "SELECT count(*) FROM deedpoll_citizen_application "
                + "WHERE owner_uid = ? AND expires_at > now() AND submitted_at IS NULL",
            Integer.class, ownerUid);
        return count == null ? 0 : count;
    }

    /**
     * Inserts a draft whose expiry is now plus {@code retentionDays}.
     */
    public UUID insert(String ownerUid, String answers, String progress, String citizenship, int retentionDays) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO deedpoll_citizen_application
                (id, owner_uid, answers, progress, citizenship, created_at, updated_at, expires_at)
            VALUES (?, ?, ?::jsonb, ?::jsonb, ?::jsonb, now(), now(), now() + make_interval(days => ?))
            """, id, ownerUid, answers, progress, citizenship, retentionDays);
        return id;
    }

    public Optional<Draft> find(UUID id, String ownerUid) {
        return jdbc.query(SELECT + " WHERE id = ? AND owner_uid = ? AND expires_at > now() "
                + "AND submitted_at IS NULL", this::row, id, ownerUid).stream().findFirst();
    }

    /**
     * As {@link #find}, locking the row for the save that follows.
     */
    public Optional<Draft> findForUpdate(UUID id, String ownerUid) {
        return jdbc.query(SELECT + " WHERE id = ? AND owner_uid = ? AND expires_at > now() "
                + "AND submitted_at IS NULL FOR UPDATE", this::row, id, ownerUid).stream().findFirst();
    }

    /**
     * Saves a page: the new content, the next revision, one more save, and an expiry of now plus
     * {@code retentionDays}, never past {@code created_at} plus {@code maxDays}.
     */
    public void save(UUID id, String ownerUid, String answers, String progress, String citizenship,
                     int retentionDays, int maxDays) {
        jdbc.update("""
            UPDATE deedpoll_citizen_application
               SET answers = ?::jsonb, progress = ?::jsonb, citizenship = ?::jsonb,
                   revision = revision + 1, save_count = save_count + 1, updated_at = now(),
                   expires_at = LEAST(now() + make_interval(days => ?), created_at + make_interval(days => ?))
             WHERE id = ? AND owner_uid = ? AND submitted_at IS NULL
            """, answers, progress, citizenship, retentionDays, maxDays, id, ownerUid);
    }

    /**
     * Whether an unsubmitted draft holds money (plan 20261208, decision 9): it has a payment GOV.UK Pay reported
     * successful, or one not known to have ended unpaid (a claim in flight, a payment not yet finished, a status this
     * service does not know). Only {@code not_created}, {@code failed}, {@code cancelled} and {@code error} are known
     * to have ended unpaid. A submitted draft holds nothing: its payment paid for its case.
     */
    static final String HOLDS_MONEY = """
        (a.submitted_at IS NULL AND EXISTS (SELECT 1 FROM deedpoll_citizen_payment p
            WHERE p.draft_id = a.id AND p.owner_uid = a.owner_uid
              AND p.status NOT IN ('not_created', 'failed', 'cancelled', 'error')))
        """;

    /**
     * Deletes up to {@code batchSize} drafts whose expiry has passed, {@code FOR UPDATE SKIP LOCKED} so concurrent
     * runs never take one row twice. A draft that {@link #HOLDS_MONEY} is never deleted here: money taken must never
     * lose its draft.
     *
     * <p>Two statements in the caller's transaction, never one. The first locks the candidates; the second re-asks
     * {@link #HOLDS_MONEY} with a snapshot taken after those locks are held. A payment claim locks its draft
     * {@code FOR SHARE} and commits at once, so a single statement whose snapshot was taken before a claim committed
     * could lock the draft after the claim released it, still not see the claim, and delete a draft whose payment is
     * about to be created. Here, a claim either holds its lock when the draft is locked (and the draft is skipped),
     * committed before it (and the second statement sees it), or waits for this transaction and finds the draft gone.
     *
     * @return the ids of the drafts deleted
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> deleteExpired(int batchSize) {
        List<UUID> locked = jdbc.query("""
            SELECT a.id FROM deedpoll_citizen_application a WHERE a.expires_at <= now() AND NOT %s
             ORDER BY a.expires_at, a.id LIMIT ? FOR UPDATE SKIP LOCKED
            """.formatted(HOLDS_MONEY), (rs, i) -> rs.getObject("id", UUID.class), batchSize);
        if (locked.isEmpty()) {
            return List.of();
        }
        List<UUID> deleted = jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                DELETE FROM deedpoll_citizen_application a WHERE a.id = ANY (?) AND NOT %s
                RETURNING a.id
                """.formatted(HOLDS_MONEY));
            statement.setArray(1, connection.createArrayOf("uuid", locked.toArray()));
            return statement;
        }, (rs, i) -> rs.getObject("id", UUID.class));
        discardStagedFiles(deleted);
        return deleted;
    }

    /**
     * Discards every {@code Staged} file the given drafts own (plan 20261214-citizen-5a, decision 5): the stage
     * becomes {@code Removed} and its payload is deleted, in the transaction that deletes the drafts, so a file never
     * outlives its draft. A {@code Queued} or later stage belongs to a case and is left alone; no submitted draft is
     * ever deleted here in any case. Works whether staging is enabled or not, so a switched-off environment still
     * lets go of a citizen's bytes.
     */
    private void discardStagedFiles(List<UUID> draftIds) {
        if (draftIds.isEmpty()) {
            return;
        }
        String[] owners = draftIds.stream().map(UUID::toString).toArray(String[]::new);
        List<String> stages = jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                UPDATE deedpoll_ownedstage SET state = 'Removed'
                 WHERE "ownerKind" = 'DRAFT' AND "ownerId" = ANY (?) AND state = 'Staged' RETURNING id
                """);
            statement.setArray(1, connection.createArrayOf("text", owners));
            return statement;
        }, (rs, i) -> rs.getString("id"));
        if (stages.isEmpty()) {
            return;
        }
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("DELETE FROM deedpoll_stagedpayload WHERE id = ANY (?)");
            statement.setArray(1, connection.createArrayOf("text", stages.toArray()));
            return statement;
        });
    }

    /**
     * How many drafts are more than {@code hours} hours past their expiry and still stored, other than those kept
     * because they hold money (counted by {@link #countPaidExpired}).
     */
    public int countOverdue(int hours) {
        Integer count = jdbc.queryForObject("""
            SELECT count(*) FROM deedpoll_citizen_application a
             WHERE a.expires_at <= now() - make_interval(hours => ?) AND NOT %s
            """.formatted(HOLDS_MONEY), Integer.class, hours);
        return count == null ? 0 : count;
    }

    /**
     * How many expired, unsubmitted drafts are kept because GOV.UK Pay last reported their payment successful: money
     * taken for an application that was never submitted, for an operator to resolve.
     */
    public int countPaidExpired() {
        Integer count = jdbc.queryForObject("""
            SELECT count(*) FROM deedpoll_citizen_application a
             WHERE a.expires_at <= now() AND a.submitted_at IS NULL AND EXISTS (
                SELECT 1 FROM deedpoll_citizen_payment p
                 WHERE p.draft_id = a.id AND p.owner_uid = a.owner_uid AND p.status = 'success')
            """, Integer.class);
        return count == null ? 0 : count;
    }

    /**
     * What {@link #deleteUnlessHoldsMoney} did.
     */
    public enum DeleteOutcome {
        /** The draft was deleted. */
        DELETED,
        /** The draft is the owner's, unexpired and unsubmitted, but holds money, so it was left alone. */
        HOLDS_MONEY,
        /** There is no such draft for this owner (another citizen's, expired, submitted or unknown). */
        NOT_FOUND
    }

    /**
     * The citizen's own delete (plan 20261214, decision 5): a draft that {@link #HOLDS_MONEY} is never deleted.
     *
     * <p>Two statements in the caller's transaction, never one, for the reason {@link #deleteExpired} gives: the first
     * locks the owner's draft {@code FOR UPDATE}; the second re-asks {@link #HOLDS_MONEY} with a snapshot taken after
     * that lock is held, so a payment claim that committed while this waited for the lock is seen, and one that comes
     * later waits for this transaction and finds the draft gone.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public DeleteOutcome deleteUnlessHoldsMoney(UUID id, String ownerUid) {
        if (findForUpdate(id, ownerUid).isEmpty()) {
            return DeleteOutcome.NOT_FOUND;
        }
        int deleted = jdbc.update("""
            DELETE FROM deedpoll_citizen_application a WHERE a.id = ? AND a.owner_uid = ? AND NOT %s
            """.formatted(HOLDS_MONEY), id, ownerUid);
        if (deleted == 0) {
            return DeleteOutcome.HOLDS_MONEY;
        }
        discardStagedFiles(List.of(id));
        return DeleteOutcome.DELETED;
    }

    /**
     * Marks a draft submitted, linking it to the case it became. Called in the submit's transaction, after
     * {@link #findForUpdate} locked the row; a submitted draft is hidden from every read and write above, its
     * answers are cleared (they now live on the case, and application deletion would not reach them), and it is
     * left to expire (the {@code deedpoll_citizen_submission} record, not this row, is the durable link).
     */
    public void markSubmitted(UUID id, String ownerUid, String deedPollId) {
        jdbc.update("""
            UPDATE deedpoll_citizen_application SET submitted_at = now(), deed_poll_id = ?::uuid, updated_at = now(),
                   answers = '{}'::jsonb, progress = '[]'::jsonb, citizenship = NULL
             WHERE id = ? AND owner_uid = ? AND submitted_at IS NULL
            """, deedPollId, id, ownerUid);
    }

    /**
     * The owner's unsubmitted, unexpired drafts, newest first; at most {@link #MAX_DRAFTS} exist. One statement, no
     * per-draft query. A draft's title is the new name of the person whose name changes:
     * {@code minorsnewname_text_1..3} when {@code journeytype_radios_1} is {@code Minor}, else
     * {@code ajnewname_text_1..3}, each only when it is a JSON string
     * (plan 20261214-citizen-minor-journey, decision 14).
     */
    public List<Summary> list(String ownerUid) {
        return jdbc.query("""
            SELECT a.id, a.created_at, a.updated_at, a.expires_at,
                   CASE WHEN jsonb_typeof(a.answers -> 'journeytype_radios_1') = 'string'
                        THEN a.answers ->> 'journeytype_radios_1' END AS journey_type,
                   CASE WHEN jsonb_typeof(a.answers -> (t.name_field || '1')) = 'string'
                        THEN a.answers ->> (t.name_field || '1') END AS new_forename,
                   CASE WHEN jsonb_typeof(a.answers -> (t.name_field || '2')) = 'string'
                        THEN a.answers ->> (t.name_field || '2') END AS new_middle_name,
                   CASE WHEN jsonb_typeof(a.answers -> (t.name_field || '3')) = 'string'
                        THEN a.answers ->> (t.name_field || '3') END AS new_surname,
                   NOT %s AS deletable,
                   COALESCE((SELECT p.status = 'success' FROM deedpoll_citizen_payment p
                              WHERE p.draft_id = a.id AND p.owner_uid = a.owner_uid AND p.status <> 'not_created'
                              ORDER BY p.created_at DESC, p.id DESC LIMIT 1), false) AS paid
              FROM deedpoll_citizen_application a
             CROSS JOIN LATERAL (SELECT CASE WHEN jsonb_typeof(a.answers -> 'journeytype_radios_1') = 'string'
                                              AND a.answers ->> 'journeytype_radios_1' = 'Minor'
                                             THEN 'minorsnewname_text_' ELSE 'ajnewname_text_' END AS name_field) t
             WHERE a.owner_uid = ? AND a.expires_at > now() AND a.submitted_at IS NULL
             ORDER BY a.updated_at DESC, a.id
            """.formatted(HOLDS_MONEY), (rs, i) -> new Summary(rs.getObject("id", UUID.class),
            rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(),
            rs.getTimestamp("expires_at").toInstant(), rs.getString("journey_type"), rs.getString("new_forename"),
            rs.getString("new_middle_name"), rs.getString("new_surname"), rs.getBoolean("deletable"),
            rs.getBoolean("paid")), ownerUid);
    }

    private static final String SELECT = """
        SELECT id, answers::text AS answers, progress::text AS progress, citizenship::text AS citizenship, revision,
               save_count, created_at, updated_at, expires_at
          FROM deedpoll_citizen_application
        """;

    private Draft row(java.sql.ResultSet rs, int index) throws java.sql.SQLException {
        return new Draft(rs.getObject("id", UUID.class), rs.getString("answers"), rs.getString("progress"),
            rs.getString("citizenship"), rs.getInt("revision"), rs.getInt("save_count"),
            rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(),
            rs.getTimestamp("expires_at").toInstant());
    }
}
