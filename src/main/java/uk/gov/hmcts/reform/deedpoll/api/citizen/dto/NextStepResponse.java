package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenNextStep;

/**
 * A dashboard line's {@code next_step} (plan 20261214-citizen-4a, decision 5): the usual days and whether the step is
 * taking longer. Never a count, another percentile or a date.
 */
@Schema(name = "CitizenNextStep", description = "How long the step being waited for usually takes.")
public record NextStepResponse(
    @Schema(description = "The usual length of this step, in whole calendar days, rounded up; at least 1.",
        requiredMode = Schema.RequiredMode.REQUIRED, minimum = "1")
    @JsonProperty("usual_days") int usualDays,
    @Schema(description = "True when more calendar days than usual_days have passed since this step started; web "
        + "then says \"This is taking longer than usual.\" with no number.",
        requiredMode = Schema.RequiredMode.REQUIRED)
    @JsonProperty("longer_than_usual") boolean longerThanUsual) {

    /**
     * Null for a null step, so a line with no figure carries {@code "next_step": null}.
     */
    public static NextStepResponse from(CitizenNextStep step) {
        return step == null ? null : new NextStepResponse(step.usualDays(), step.longerThanUsual());
    }
}
