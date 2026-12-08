package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftRefusal;

/**
 * The 409 body of a refused draft write: fixed words and the code a client branches on.
 *
 * @param error the refusal's words, safe to show
 * @param code  which refusal it is
 */
public record DraftError(String error, CitizenDraftRefusal code) {

    public static DraftError from(CitizenDraftConflictError refusal) {
        return new DraftError(refusal.getMessage(), refusal.refusal());
    }
}
