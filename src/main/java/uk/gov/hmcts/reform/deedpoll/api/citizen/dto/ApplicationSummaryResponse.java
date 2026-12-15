package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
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
public record ApplicationSummaryResponse(
    @Schema(description = "The draft's id, for a draft and for a submitted application alike.",
        requiredMode = Schema.RequiredMode.REQUIRED)
    UUID id,
    @Schema(description = "adult or minor, from the journey's answers or the case; null when not yet known. No "
        + "other value is sent.", nullable = true)
    String kind,
    @Schema(description = "The new name, its parts joined with single spaces; null when no part is given.",
        nullable = true)
    String title,
    @Schema(description = "The citizen's status for the application. IN_PROGRESS is an unsubmitted draft; the rest "
        + "are a submitted application's. Never the office's case state.", requiredMode = Schema.RequiredMode.REQUIRED)
    CitizenApplicationStatus status,
    @Schema(description = "CONTINUE for every draft (the journey resumes any payment), NONE when submitted.",
        requiredMode = Schema.RequiredMode.REQUIRED)
    CitizenApplicationAction action,
    @Schema(description = "When the draft was started; null for a submitted application whose draft has expired.",
        nullable = true)
    @JsonProperty("started_at") Instant startedAt,
    @Schema(description = "When the draft was last saved; null when submitted.", nullable = true)
    @JsonProperty("updated_at") Instant updatedAt,
    @Schema(description = "When the draft will be deleted unless saved again; null when submitted.", nullable = true)
    @JsonProperty("expires_at") Instant expiresAt,
    @Schema(description = "When the application was submitted; null for a draft.", nullable = true)
    @JsonProperty("submitted_at") Instant submittedAt,
    @Schema(description = "The application's reference; null for a draft.", nullable = true)
    String reference,
    @Schema(description = "Whether a delete may be offered: false when the draft holds money on its stored payment "
        + "status, and always false when submitted. A delete may still be refused 409 HOLDS_PAYMENT.",
        requiredMode = Schema.RequiredMode.REQUIRED)
    boolean deletable,
    @Schema(description = "Whether the draft's latest stored payment status is success. A display hint, never "
        + "evidence of payment; false when submitted.", requiredMode = Schema.RequiredMode.REQUIRED)
    boolean paid,
    @Schema(description = "How long the step this application is waiting at the court for usually takes; null for "
        + "a draft, for a step with no usual length, and whenever the figure is not known.", nullable = true)
    @JsonProperty("next_step") NextStepResponse nextStep) {

    public static ApplicationSummaryResponse from(CitizenApplicationView view) {
        return new ApplicationSummaryResponse(view.id(), view.kind(), view.title(), view.status(), view.action(),
            view.startedAt(), view.updatedAt(), view.expiresAt(), view.submittedAt(), view.reference(),
            view.deletable(), view.paid(), NextStepResponse.from(view.nextStep()));
    }
}
