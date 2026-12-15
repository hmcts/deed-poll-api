package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftService;

import java.time.Instant;
import java.util.UUID;

/**
 * A draft as its owner reads it. Never the owner's uid, and no save count.
 *
 * <p>{@code updated_at} is required by deed-poll-web's client, which refuses a draft without it as an invalid
 * response and tells the citizen the service is unavailable; the list's {@code ApplicationSummaryResponse} carries it
 * too.
 */
public record ApplicationResponse(UUID id, JsonNode answers, JsonNode progress, JsonNode citizenship, int revision,
                                  @JsonProperty("expires_at") Instant expiresAt,
                                  @JsonProperty("created_at") Instant createdAt,
                                  @JsonProperty("updated_at") Instant updatedAt) {

    public static ApplicationResponse from(CitizenDraftService.View view) {
        return new ApplicationResponse(view.id(), view.answers(), view.progress(), view.citizenship(),
            view.revision(), view.expiresAt(), view.createdAt(), view.updatedAt());
    }
}
