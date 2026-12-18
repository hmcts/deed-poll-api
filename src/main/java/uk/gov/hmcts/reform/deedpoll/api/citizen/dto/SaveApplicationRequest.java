package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * One page save. Absent {@code answers}, {@code progress} and {@code citizenship} leave the stored value alone; a
 * null answer removes its field, and a null {@code citizenship} clears it.
 *
 * @param revision the revision the citizen read; a stale one is a 409
 */
public record SaveApplicationRequest(Integer revision, JsonNode answers, JsonNode progress, JsonNode citizenship) {
}
