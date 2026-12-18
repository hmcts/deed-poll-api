package uk.gov.hmcts.reform.deedpoll.api;

import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenEvidenceRetryError;

/**
 * The 409 body of a refused staff retry of a citizen's evidence: the fixed words, and the code a client branches on.
 * Neither names a file.
 *
 * @param error the refusal's fixed words, safe to show
 * @param code which refusal it is
 */
public record CitizenEvidenceError(String error, CitizenEvidenceRetryError.Code code) {

    public static CitizenEvidenceError from(CitizenEvidenceRetryError refusal) {
        return new CitizenEvidenceError(refusal.getMessage(), refusal.code());
    }
}
