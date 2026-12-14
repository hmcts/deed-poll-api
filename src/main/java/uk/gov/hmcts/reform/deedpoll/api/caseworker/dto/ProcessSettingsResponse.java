package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings;
import uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettingsTimes;

import java.time.LocalDateTime;

/** Revision zero and null attribution mean the seeded values have never been changed. */
public record ProcessSettingsResponse(
    @Schema(description = "The processing window: how long a Master has to give a direction before the referral is"
        + " unassigned, in minutes (1 to 30 days). The wire name is the former claim window's.",
        minimum = "1440", maximum = "43200", format = "int32") int referralClaimExpiryMinutes,
    @Schema(description = "How often a Master is reminded of their undirected referrals, in hours.",
        minimum = "1", maximum = "168", format = "int32") int reminderIntervalHours,
    @Schema(description = "The most referrals that can be sent to Masters in one referral window, across"
        + " all Masters.",
        minimum = "1", maximum = "100", format = "int32") int windowCap,
    @Schema(description = "The morning referral window's start, Europe/London, HH:mm.",
        pattern = ProcessSettingsTimes.PATTERN) String morningWindowStart,
    @Schema(description = "The morning referral window's end, Europe/London, HH:mm.",
        pattern = ProcessSettingsTimes.PATTERN) String morningWindowEnd,
    @Schema(description = "The afternoon referral window's start, Europe/London, HH:mm.",
        pattern = ProcessSettingsTimes.PATTERN) String afternoonWindowStart,
    @Schema(description = "The afternoon referral window's end, Europe/London, HH:mm.",
        pattern = ProcessSettingsTimes.PATTERN) String afternoonWindowEnd,
    @Schema(description = "How long a confirmed application deletion can still be restored by a Delivery Manager"
        + " before it is made permanent, in days. A change applies only to deletions confirmed after it.",
        minimum = "1", maximum = "90", format = "int32") int deletionGraceDays,
    @Schema(description = "How long a citizen's saved draft application is kept after its last save, in days."
        + " A change applies only to drafts saved after it.",
        minimum = "1", maximum = "90", format = "int32") int draftRetentionDays,
    @Schema(description = "The citizen's application fee, in whole pence. Null until a Delivery Manager sets it;"
        + " while it is null no citizen can start a payment. A change applies only to payments started after it.",
        nullable = true, minimum = "1", maximum = "100000", format = "int32") Integer feeAmountPence,
    int revision,
    @Schema(nullable = true) LocalDateTime updatedAt,
    @Schema(nullable = true) String updatedBy) {

    public static ProcessSettingsResponse from(ProcessSettings settings) {
        return new ProcessSettingsResponse(settings.referralClaimExpiryMinutes(), settings.reminderIntervalHours(),
            settings.windowCap(), ProcessSettingsTimes.format(settings.morningWindowStart()),
            ProcessSettingsTimes.format(settings.morningWindowEnd()),
            ProcessSettingsTimes.format(settings.afternoonWindowStart()),
            ProcessSettingsTimes.format(settings.afternoonWindowEnd()), settings.deletionGraceDays(),
            settings.draftRetentionDays(), settings.feeAmountPence(), settings.revision(), settings.updatedAt(),
            settings.updatedBy());
    }
}
