package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Summary;

import java.time.Instant;
import java.util.UUID;

/** One line of a citizen's list of drafts. */
public record ApplicationSummaryResponse(UUID id, @JsonProperty("updated_at") Instant updatedAt,
                                         @JsonProperty("expires_at") Instant expiresAt) {

    public static ApplicationSummaryResponse from(Summary summary) {
        return new ApplicationSummaryResponse(summary.id(), summary.updatedAt(), summary.expiresAt());
    }
}
