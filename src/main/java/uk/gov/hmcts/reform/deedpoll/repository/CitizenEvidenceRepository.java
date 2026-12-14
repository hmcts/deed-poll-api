package uk.gov.hmcts.reform.deedpoll.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField;

import java.util.EnumSet;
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
        EvidenceField supporting = EvidenceField.SUPPORTING_DOCUMENTS;
        EvidenceField consent = EvidenceField.CONSENT_LETTER;
        return jdbc.update("""
            WITH queued AS (
                UPDATE deedpoll_ownedstage
                   SET state = 'Queued', "caseId" = ?,
                       "documentTypeId" = CASE field WHEN ? THEN ? WHEN ? THEN ? END
                 WHERE "ownerKind" = 'DRAFT' AND "ownerId" = ? AND subject = ? AND state = 'Staged'
                RETURNING id)
            INSERT INTO deedpoll_citizen_evidence (id, stage_id, case_id)
            SELECT gen_random_uuid(), id, ? FROM queued
            """, caseId, supporting.wireName(), supporting.documentTypeId(), consent.wireName(),
            consent.documentTypeId(), draftId.toString(), ownerUid, caseId);
    }
}
