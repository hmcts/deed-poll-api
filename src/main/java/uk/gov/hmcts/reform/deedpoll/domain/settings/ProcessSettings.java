package uk.gov.hmcts.reform.deedpoll.domain.settings;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;

/**
 * The Delivery Manager's process settings; attribution excludes the private authenticated subject.
 *
 * <p>One component per live value, each its own typed column in V40 or V42, so a later value is a later migration
 * with its own check rather than a key in a bag. The deletion grace period is V50's, the draft retention V58's and the
 * fee V64's. The fee is the one setting that may be unset: {@code feeAmountPence} is null until a Delivery Manager sets
 * it, and nothing invents an amount.
 */
public record ProcessSettings(Duration processingWindow, Duration reminderInterval, int windowCap,
                              LocalTime morningWindowStart, LocalTime morningWindowEnd,
                              LocalTime afternoonWindowStart, LocalTime afternoonWindowEnd,
                              Duration deletionGracePeriod, Duration draftRetention, Integer feeAmountPence,
                              int revision,
                              LocalDateTime updatedAt, String updatedBy) {

    /**
     * The processing window's name in a request, a response, the history table and the audit event. It was the claim
     * window's, and keeps the wire name so the admin that sends it keeps working.
     */
    public static final String REFERRAL_CLAIM_EXPIRY_MINUTES = "referralClaimExpiryMinutes";

    public static final String REMINDER_INTERVAL_HOURS = "reminderIntervalHours";

    public static final String WINDOW_CAP = "windowCap";

    public static final String MORNING_WINDOW_START = "morningWindowStart";

    public static final String MORNING_WINDOW_END = "morningWindowEnd";

    public static final String AFTERNOON_WINDOW_START = "afternoonWindowStart";

    public static final String AFTERNOON_WINDOW_END = "afternoonWindowEnd";

    /** How long a confirmed application deletion can still be restored, in whole days. */
    public static final String DELETION_GRACE_DAYS = "deletionGraceDays";

    /** How long a citizen's saved draft is kept after its last save, in whole days. */
    public static final String DRAFT_RETENTION_DAYS = "draftRetentionDays";

    /** The citizen's application fee, in whole pence; unset until a Delivery Manager sets it. */
    public static final String FEE_AMOUNT_PENCE = "feeAmountPence";

    /** Every setting's name, in the order a change lists them. */
    public static final List<String> FIELDS = List.of(REFERRAL_CLAIM_EXPIRY_MINUTES, REMINDER_INTERVAL_HOURS,
        WINDOW_CAP, MORNING_WINDOW_START, MORNING_WINDOW_END, AFTERNOON_WINDOW_START, AFTERNOON_WINDOW_END,
        DELETION_GRACE_DAYS, DRAFT_RETENTION_DAYS, FEE_AMOUNT_PENCE);

    /** The four window times, without the zone they are read in. */
    public static final List<String> WINDOW_FIELDS =
        List.of(MORNING_WINDOW_START, MORNING_WINDOW_END, AFTERNOON_WINDOW_START, AFTERNOON_WINDOW_END);

    /** The processing window as stored and published: whole minutes. */
    public int referralClaimExpiryMinutes() {
        return Math.toIntExact(processingWindow.toMinutes());
    }

    /** The reminder interval as stored and published: whole hours. */
    public int reminderIntervalHours() {
        return Math.toIntExact(reminderInterval.toHours());
    }

    /** The deletion grace period as stored and published: whole days. */
    public int deletionGraceDays() {
        return Math.toIntExact(deletionGracePeriod.toDays());
    }

    /** The draft retention as stored and published: whole days. */
    public int draftRetentionDays() {
        return Math.toIntExact(draftRetention.toDays());
    }

    /** The fee in whole pence, or empty while no Delivery Manager has set one. */
    public Optional<Integer> fee() {
        return Optional.ofNullable(feeAmountPence);
    }

    /** These values under a new revision and attribution. */
    public ProcessSettings revised(int nextRevision, LocalDateTime at, String by) {
        return new ProcessSettings(processingWindow, reminderInterval, windowCap, morningWindowStart,
                                   morningWindowEnd, afternoonWindowStart, afternoonWindowEnd, deletionGracePeriod,
                                   draftRetention, feeAmountPence, nextRevision, at, by);
    }

    public ReferralWindowTimes referralWindows() {
        return new ReferralWindowTimes(morningWindowStart, morningWindowEnd, afternoonWindowStart, afternoonWindowEnd);
    }

    /**
     * A setting as the history table and the response write it: a whole number, or a time as {@code HH:mm}. Null only
     * for a fee that has never been set, which the history table records as no previous value.
     */
    public String valueOf(String field) {
        return switch (field) {
            case REFERRAL_CLAIM_EXPIRY_MINUTES -> String.valueOf(referralClaimExpiryMinutes());
            case REMINDER_INTERVAL_HOURS -> String.valueOf(reminderIntervalHours());
            case WINDOW_CAP -> String.valueOf(windowCap);
            case MORNING_WINDOW_START -> ProcessSettingsTimes.format(morningWindowStart);
            case MORNING_WINDOW_END -> ProcessSettingsTimes.format(morningWindowEnd);
            case AFTERNOON_WINDOW_START -> ProcessSettingsTimes.format(afternoonWindowStart);
            case AFTERNOON_WINDOW_END -> ProcessSettingsTimes.format(afternoonWindowEnd);
            case DELETION_GRACE_DAYS -> String.valueOf(deletionGraceDays());
            case DRAFT_RETENTION_DAYS -> String.valueOf(draftRetentionDays());
            case FEE_AMOUNT_PENCE -> feeAmountPence == null ? null : String.valueOf(feeAmountPence);
            default -> throw new IllegalArgumentException("Not a process setting: " + field);
        };
    }
}
