package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * The first page of a draft. Shape and size are checked by the service, which names a field and never a value.
 *
 * @param answers     field name to text, a list of text or a map of text
 * @param progress    the pages visited
 * @param citizenship optional, shaped as answers
 */
public record CreateApplicationRequest(JsonNode answers, JsonNode progress, JsonNode citizenship) {
}
