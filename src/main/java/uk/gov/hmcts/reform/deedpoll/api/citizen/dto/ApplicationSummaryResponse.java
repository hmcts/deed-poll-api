package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenApplicationAction;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenApplicationStatus;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenApplicationView;

import java.time.Instant;
import java.util.UUID;

/**
 * One line of a citizen's list of applications (plan 20261214, decision 1). {@code id}, {@code updated_at} and
 * {@code expires_at} keep the meaning they had before the dashboard; every other property was added beside them.
 * Built field by field from a {@link CitizenApplicationView}, so nothing reaches the citizen that is not named here.
 */
public record ApplicationSummaryResponse(UUID id, String kind, String title, CitizenApplicationStatus status,
                                         CitizenApplicationAction action,
                                         @JsonProperty("started_at") Instant startedAt,
                                         @JsonProperty("updated_at") Instant updatedAt,
                                         @JsonProperty("expires_at") Instant expiresAt,
                                         @JsonProperty("submitted_at") Instant submittedAt,
                                         String reference, boolean deletable, boolean paid) {

    public static ApplicationSummaryResponse from(CitizenApplicationView view) {
        return new ApplicationSummaryResponse(view.id(), view.kind(), view.title(), view.status(), view.action(),
            view.startedAt(), view.updatedAt(), view.expiresAt(), view.submittedAt(), view.reference(),
            view.deletable(), view.paid());
    }
}
