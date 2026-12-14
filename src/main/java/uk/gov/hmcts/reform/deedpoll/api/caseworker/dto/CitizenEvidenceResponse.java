package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import uk.gov.hmcts.reform.deedpoll.repository.CitizenEvidenceRepository.Repairable;

import java.util.UUID;

/**
 * One queued citizen file after a staff retry (plan 20261214-citizen-5a, decision 8). Ids and fixed codes only: no
 * file name, size, checksum, uid, stage id or document id.
 *
 * @param id the queue row, which {@code POST /caseworker/citizen-evidence/{id}/retry} addresses
 * @param caseId the case it is queued for
 * @param state {@code Waiting}, {@code Attaching}, {@code Attached} or {@code NeedsAttention}
 * @param attempts the temporary outcomes spent since it was queued or last retried
 * @param outcome the fixed code of why it needs attention, or null
 */
public record CitizenEvidenceResponse(UUID id, String caseId, String state, int attempts, String outcome) {

    public static CitizenEvidenceResponse from(Repairable row) {
        return new CitizenEvidenceResponse(row.id(), row.caseId(), row.state(), row.attempts(), row.outcome());
    }
}
