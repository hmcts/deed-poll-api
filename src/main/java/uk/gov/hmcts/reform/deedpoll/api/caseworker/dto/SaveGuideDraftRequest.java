package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import uk.gov.hmcts.reform.deedpoll.api.KeyedRequestBody;

/**
 * A guide's draft, whole: {@code revision}, {@code title}, {@code summary} and {@code blocks}. Keyed, so an unknown
 * key is refused on its path rather than dropped.
 */
public final class SaveGuideDraftRequest extends KeyedRequestBody {
}
