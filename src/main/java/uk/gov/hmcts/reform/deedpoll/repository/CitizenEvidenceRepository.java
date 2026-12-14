package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField;
import uk.gov.hmcts.reform.deedpoll.entity.DeletionFenceSql;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DocumentStorageState;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A citizen draft's evidence as submit sees it (plan 20261214-citizen-5a, decision 6): which upload fields hold a live
 * file, and the move of every live file onto the new case's queue ({@code deedpoll_citizen_evidence}, V66).
 *
 * <p>Every statement is scoped to the draft and its owner's {@code uid}, as the stage records them. Nothing here reads
 * or returns a file name, size, checksum or byte.
 */
@Repository
public class CitizenEvidenceRepository {

    /**
     * {@code CASE field} with one {@code WHEN ? THEN ?} per {@link EvidenceField}, bound in declaration order, so no
     * field can be queued with a null type (which V66's shape CHECK would refuse, failing the whole submit).
     * Placeholders only, never values.
     */
    private static final String TYPE_BY_FIELD = "CASE field "
        + String.join(" ", Collections.nCopies(EvidenceField.values().length, "WHEN ? THEN ?")) + " END";

    private final JdbcTemplate jdbc;

    public CitizenEvidenceRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The fields for which the owner's draft holds at least one live ({@code Staged}) file.
     */
    public Set<EvidenceField> heldFields(UUID draftId, String ownerUid) {
        Set<EvidenceField> held = EnumSet.noneOf(EvidenceField.class);
        jdbc.query("""
            SELECT DISTINCT field FROM deedpoll_ownedstage
             WHERE "ownerKind" = 'DRAFT' AND "ownerId" = ? AND subject = ? AND state = 'Staged'
            """, row -> {
                EvidenceField.of(row.getString(1)).ifPresent(held::add);
            }, draftId.toString(), ownerUid);
        return held;
    }

    /**
     * Moves every live file of the owner's draft to {@code Queued}, bound to the case and to its field's document type
     * ({@link EvidenceField#documentTypeId}), and writes one {@code Waiting} queue row for each, in the caller's
     * transaction: the case's create. Answers the number queued.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int queue(UUID draftId, String ownerUid, String caseId) {
        List<Object> arguments = new ArrayList<>();
        arguments.add(caseId);
        for (EvidenceField field : EvidenceField.values()) {
            arguments.add(field.wireName());
            arguments.add(field.documentTypeId());
        }
        arguments.add(draftId.toString());
        arguments.add(ownerUid);
        arguments.add(caseId);
        return jdbc.update("""
            WITH queued AS (
                UPDATE deedpoll_ownedstage
                   SET state = 'Queued', "caseId" = ?,
                       "documentTypeId" =\s""" + TYPE_BY_FIELD + """

                 WHERE "ownerKind" = 'DRAFT' AND "ownerId" = ? AND subject = ? AND state = 'Staged'
                RETURNING id)
            INSERT INTO deedpoll_citizen_evidence (id, stage_id, case_id)
            SELECT gen_random_uuid(), id, ? FROM queued
            """, arguments.toArray());
    }

    /**
     * One queue row claimed by the attachment job (decision 8): its id, its stage, its case and the attempts it had
     * spent when claimed. Ids only.
     */
    public record Claimed(UUID id, String stageId, String caseId, int attempts) { }

    /** A document row's storage state and how many uploads it has sent. */
    public record DocumentRow(DocumentStorageState state, int uploadAttempts) { }

    /**
     * Claims the next due row, in its own statement, with a lease: a {@code Waiting} row whose time has come, or an
     * {@code Attaching} row whose lease has expired (a worker that died mid-promotion), and only on a live case that
     * is linked to CCD. An unlinked case's rows are not claimed at all, so waiting costs them nothing. {@code SKIP
     * LOCKED}, so two pods never claim one row; the row's state then says it is held.
     */
    public Optional<Claimed> claimNext(UUID leaseOwner, Duration lease) {
        List<Claimed> claimed = jdbc.query("""
            UPDATE deedpoll_citizen_evidence e
               SET state = 'Attaching', lease_owner = ?,
                   lease_expires_at = now() + make_interval(secs => ?), updated_at = now()
             WHERE e.id = (
                SELECT q.id FROM deedpoll_citizen_evidence q JOIN deedpoll_deedpoll d ON d.id = q.case_id
                 WHERE ((q.state = 'Waiting' AND q.next_attempt_at <= now())
                        OR (q.state = 'Attaching' AND q.lease_expires_at <= now()))
                   AND d."ccdCaseReference" IS NOT NULL AND\s""" + DeletionFenceSql.UNFENCED_CASE + """
                 ORDER BY q.next_attempt_at, q.id
                 LIMIT 1 FOR UPDATE OF q SKIP LOCKED)
            RETURNING e.id, e.stage_id, e.case_id, e.attempts
            """, (row, index) -> new Claimed(row.getObject(1, UUID.class), row.getString(2), row.getString(3),
                row.getInt(4)), leaseOwner, (double) lease.toMillis() / 1000);
        return claimed.stream().findFirst();
    }

    /** The claimed row is attached. Answers whether this worker still held it. */
    public boolean attached(UUID id, UUID leaseOwner) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_evidence
               SET state = 'Attached', outcome = NULL, lease_owner = NULL, lease_expires_at = NULL, updated_at = now()
             WHERE id = ? AND lease_owner = ? AND state = 'Attaching'
            """, id, leaseOwner) == 1;
    }

    /**
     * The claimed row goes back to {@code Waiting} until {@code after} has passed, with {@code attempts} spent (the
     * same number for a wait that costs nothing).
     */
    public boolean waitAgain(UUID id, UUID leaseOwner, int attempts, Duration after) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_evidence
               SET state = 'Waiting', attempts = ?, next_attempt_at = now() + make_interval(secs => ?),
                   lease_owner = NULL, lease_expires_at = NULL, updated_at = now()
             WHERE id = ? AND lease_owner = ? AND state = 'Attaching'
            """, attempts, (double) after.toMillis() / 1000, id, leaseOwner) == 1;
    }

    /**
     * The claimed row needs a person: {@code outcome} is a fixed code, never a message.
     */
    public boolean needsAttention(UUID id, UUID leaseOwner, int attempts, String outcome) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_evidence
               SET state = 'NeedsAttention', attempts = ?, outcome = ?, noted_at = NULL,
                   lease_owner = NULL, lease_expires_at = NULL, updated_at = now()
             WHERE id = ? AND lease_owner = ? AND state = 'Attaching'
            """, attempts, outcome, id, leaseOwner) == 1;
    }

    /**
     * Live, unfenced cases with a {@code NeedsAttention} row whose case note is still owed, at most {@code limit}.
     */
    public List<String> casesOwedANote(int limit) {
        return jdbc.queryForList("""
            SELECT DISTINCT q.case_id FROM deedpoll_citizen_evidence q JOIN deedpoll_deedpoll d ON d.id = q.case_id
             WHERE q.state = 'NeedsAttention' AND q.noted_at IS NULL AND\s""" + DeletionFenceSql.UNFENCED_CASE + """
             ORDER BY q.case_id LIMIT ?
            """, String.class, limit);
    }

    /**
     * Stamps every row on the case still owed a note, in the note's own transaction, and answers how many: zero when
     * another pod got there first, which waits on these rows' locks and then finds nothing.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public int markNoted(String caseId) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_evidence SET noted_at = now(), updated_at = now()
             WHERE case_id = ? AND state = 'NeedsAttention' AND noted_at IS NULL
            """, caseId);
    }

    /** The document row a promoted stage created, as it stands, or empty if it is gone. */
    public Optional<DocumentRow> documentRow(String caseId, String documentId) {
        return jdbc.query("""
            SELECT "storageState", "storageUploadAttempts" FROM deedpoll_supportingdocument
             WHERE id = ? AND "deedPollId" = ?
            """, (row, index) -> new DocumentRow(DocumentStorageState.valueOf(row.getString(1)), row.getInt(2)),
            documentId, caseId).stream().findFirst();
    }

    /**
     * A queue row as the staff retry sees it (decision 8): its state and outcome, the case, the stage's state and,
     * once promoted, its document row's storage state and upload count. Ids and fixed codes only.
     */
    public record Repairable(UUID id, String caseId, String state, int attempts, String outcome, String stageState,
                             DocumentStorageState documentState, int documentUploadAttempts) {
        /**
         * The retry's one rule: the attach alone again, a stage never promoted, or a promoted stage whose upload was
         * never claimed ({@code UploadPending} with no send counted, so nothing can have reached CDAM), or an attached
         * file whose read-back ran out of tries ({@code Attached}, stage {@code Promoting}, {@code ATTEMPTS_EXHAUSTED}:
         * the job only reads it back again and sends nothing; a {@code READ_BACK_MISMATCH} stays refused).
         */
        public boolean safeToRetry() {
            return stageState.equals("Queued") || documentState == DocumentStorageState.Uploaded
                || documentState == DocumentStorageState.AttachUncertain
                || documentState == DocumentStorageState.UploadPending && documentUploadAttempts == 0
                || documentState == DocumentStorageState.Attached && stageState.equals("Promoting")
                    && "ATTEMPTS_EXHAUSTED".equals(outcome);
        }
    }

    /** The row with that id on a live, unfenced case, or empty. */
    public Optional<Repairable> findRepairable(UUID id) {
        return jdbc.query("""
            SELECT q.id, q.case_id, q.state, q.attempts, q.outcome, s.state, doc."storageState",
                   doc."storageUploadAttempts"
              FROM deedpoll_citizen_evidence q
              JOIN deedpoll_ownedstage s ON s.id = q.stage_id
              JOIN deedpoll_deedpoll d ON d.id = q.case_id
              LEFT JOIN deedpoll_supportingdocument doc ON doc.id = s."documentId" AND doc."deedPollId" = q.case_id
             WHERE q.id = ? AND\s""" + DeletionFenceSql.UNFENCED_CASE, (row, index) -> new Repairable(
                row.getObject(1, UUID.class), row.getString(2), row.getString(3), row.getInt(4), row.getString(5),
                row.getString(6), row.getString(7) == null ? null : DocumentStorageState.valueOf(row.getString(7)),
                row.getInt(8)),
            id).stream().findFirst();
    }

    /**
     * The staff retry's one statement: {@code NeedsAttention} back to {@code Waiting}, due now, its attempts reset and
     * its outcome cleared, only while the retry's rule ({@link Repairable#safeToRetry}) still holds and the case is
     * live and unfenced. Repeats every condition, so a stale read cannot slip past it; answers whether it moved.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean retry(UUID id) {
        return jdbc.update("""
            UPDATE deedpoll_citizen_evidence q
               SET state = 'Waiting', attempts = 0, outcome = NULL, next_attempt_at = now(), updated_at = now()
              FROM deedpoll_ownedstage s, deedpoll_deedpoll d
             WHERE q.id = ? AND q.state = 'NeedsAttention' AND s.id = q.stage_id AND d.id = q.case_id
               AND (s.state = 'Queued'
                    OR EXISTS (SELECT 1 FROM deedpoll_supportingdocument doc
                                WHERE doc.id = s."documentId" AND doc."deedPollId" = q.case_id
                                  AND (doc."storageState" IN ('Uploaded', 'AttachUncertain')
                                       OR doc."storageState" = 'UploadPending'
                                          AND doc."storageUploadAttempts" = 0
                                       OR doc."storageState" = 'Attached' AND s.state = 'Promoting'
                                          AND q.outcome = 'ATTEMPTS_EXHAUSTED')))
               AND\s""" + DeletionFenceSql.UNFENCED_CASE, id) == 1;
    }
}
