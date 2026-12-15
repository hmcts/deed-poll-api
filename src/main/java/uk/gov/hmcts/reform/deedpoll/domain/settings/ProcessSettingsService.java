package uk.gov.hmcts.reform.deedpoll.domain.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntities;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntry;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Capability;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.entity.AuditClock;
import uk.gov.hmcts.reform.deedpoll.repository.ProcessSettingsRepository;

import java.time.Duration;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.AFTERNOON_WINDOW_END;
import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.AFTERNOON_WINDOW_START;
import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.DELETION_GRACE_DAYS;
import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.DRAFT_RETENTION_DAYS;
import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.FEE_AMOUNT_PENCE;
import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.WINDOW_CAP;
import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.MORNING_WINDOW_END;
import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.MORNING_WINDOW_START;
import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.REFERRAL_CLAIM_EXPIRY_MINUTES;
import static uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettings.REMINDER_INTERVAL_HOURS;

/**
 * The service's business process values, which a Delivery Manager changes while it runs, with atomic change
 * attribution and protection against stale edit forms. The shape of {@code GazetteSettingsService}, deliberately.
 *
 * <p>A change records one audit event naming the changed fields, with no values: the settings belong to no case, so
 * a value could never be disposed, and V40's own history table holds the before and after values.
 *
 * <p>Nothing is cached. Every read is the row, so a committed change applies to the next read everywhere.
 */
@Service
public class ProcessSettingsService {

    /** The shortest processing window a Delivery Manager may set, in minutes (1 day). V42's check states it too. */
    public static final int MIN_REFERRAL_CLAIM_EXPIRY_MINUTES = 1440;

    /** The longest processing window a Delivery Manager may set, in minutes (30 days). V42's check states it too. */
    public static final int MAX_REFERRAL_CLAIM_EXPIRY_MINUTES = 43200;

    public static final int MIN_REMINDER_INTERVAL_HOURS = 1;

    /** One week. V42's check states it too. */
    public static final int MAX_REMINDER_INTERVAL_HOURS = 168;

    public static final int MIN_WINDOW_CAP = 1;

    public static final int MAX_WINDOW_CAP = 100;

    /** The shortest deletion grace period, in days. V50's check states it too. */
    public static final int MIN_DELETION_GRACE_DAYS = 1;

    /** The longest deletion grace period, in days. V50's check states it too. */
    public static final int MAX_DELETION_GRACE_DAYS = 90;

    /** The shortest draft retention, in days. V58's check states it too. */
    public static final int MIN_DRAFT_RETENTION_DAYS = 1;

    /** The longest draft retention, in days. V58's check states it too. */
    public static final int MAX_DRAFT_RETENTION_DAYS = 90;

    /** The smallest fee a Delivery Manager may set, in pence. V64's check states it too. */
    public static final int MIN_FEE_AMOUNT_PENCE = 1;

    /** The largest fee a Delivery Manager may set, in pence (one thousand pounds). V64's check states it too. */
    public static final int MAX_FEE_AMOUNT_PENCE = 100_000;

    private static final String REVISION = "revision";

    private static final Set<String> KEYS;

    static {
        Set<String> keys = new HashSet<>(ProcessSettings.FIELDS);
        keys.add(REVISION);
        KEYS = Set.copyOf(keys);
    }

    /**
     * The settings are one row, {@code id = 1}, and the trail names it so.
     */
    private static final String SETTINGS_ID = "1";

    private final ProcessSettingsRepository repository;
    private final AuditTrail audit;

    public ProcessSettingsService(ProcessSettingsRepository repository, AuditTrail audit) {
        this.repository = repository;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public ProcessSettings get(CurrentUser caller) {
        caller.require(Capability.MANAGE_PROCESS_CONFIG);
        return read(false);
    }

    /**
     * The processing window and the revision are required. The other settings are optional for one release, so the
     * admin that sends only those two keeps working: an absent setting keeps its stored value, and an explicit null
     * is refused rather than read as absent.
     */
    @Transactional
    public ProcessSettings update(CurrentUser caller, Map<String, Object> fields) {
        caller.require(Capability.MANAGE_PROCESS_CONFIG);
        final String subject = caller.requireUserId();
        for (String key : fields.keySet()) {
            if (!KEYS.contains(key)) {
                throw invalid(key, "Only the process settings and revision may be supplied.");
            }
        }
        final int minutes = whole(fields, REFERRAL_CLAIM_EXPIRY_MINUTES, MIN_REFERRAL_CLAIM_EXPIRY_MINUTES,
            MAX_REFERRAL_CLAIM_EXPIRY_MINUTES, "Enter a processing window from " + MIN_REFERRAL_CLAIM_EXPIRY_MINUTES
                + " to " + MAX_REFERRAL_CLAIM_EXPIRY_MINUTES + " minutes (1 to 30 days), in whole minutes.");
        final Optional<Integer> hours = optionalWhole(fields, REMINDER_INTERVAL_HOURS, MIN_REMINDER_INTERVAL_HOURS,
            MAX_REMINDER_INTERVAL_HOURS, "Enter a reminder interval from " + MIN_REMINDER_INTERVAL_HOURS + " to "
                + MAX_REMINDER_INTERVAL_HOURS + " hours, in whole hours.");
        final Optional<Integer> cap = optionalWhole(fields, WINDOW_CAP, MIN_WINDOW_CAP,
            MAX_WINDOW_CAP, "Enter a cap from " + MIN_WINDOW_CAP + " to " + MAX_WINDOW_CAP
                + " referrals per window, across all Masters.");
        final Optional<Integer> graceDays = optionalWhole(fields, DELETION_GRACE_DAYS, MIN_DELETION_GRACE_DAYS,
            MAX_DELETION_GRACE_DAYS, "Enter a deletion grace period from " + MIN_DELETION_GRACE_DAYS + " to "
                + MAX_DELETION_GRACE_DAYS + " days, in whole days.");
        final Optional<Integer> retentionDays = optionalWhole(fields, DRAFT_RETENTION_DAYS,
            MIN_DRAFT_RETENTION_DAYS, MAX_DRAFT_RETENTION_DAYS, "Enter a draft retention from "
                + MIN_DRAFT_RETENTION_DAYS + " to " + MAX_DRAFT_RETENTION_DAYS + " days, in whole days.");
        final Optional<Integer> fee = optionalWhole(fields, FEE_AMOUNT_PENCE, MIN_FEE_AMOUNT_PENCE,
            MAX_FEE_AMOUNT_PENCE, "Enter a fee from " + MIN_FEE_AMOUNT_PENCE + " to " + MAX_FEE_AMOUNT_PENCE
                + " pence, in whole pence.");
        Map<String, LocalTime> times = new HashMap<>();
        for (String field : ProcessSettings.WINDOW_FIELDS) {
            if (fields.containsKey(field)) {
                times.put(field, ProcessSettingsTimes.parse(fields.get(field)).orElseThrow(() -> invalid(field,
                    "Enter a time from 00:00 to 23:45 as HH:mm, on the quarter hour (00, 15, 30 or 45).")));
            }
        }
        if (!(fields.get(REVISION) instanceof Integer revision) || revision < 0) {
            throw invalid(REVISION, "Reload the process settings before saving.");
        }
        ProcessSettings previous = read(true);
        // Before the no-op, so an out-of-date form holding the value the row now has is never told it saved.
        if (previous.revision() != revision) {
            throw new ConflictError("The process settings have changed. Reload them before saving.");
        }
        ProcessSettings candidate = new ProcessSettings(
            Duration.ofMinutes(minutes),
            hours.map(Duration::ofHours).orElse(previous.reminderInterval()),
            cap.orElse(previous.windowCap()),
            times.getOrDefault(MORNING_WINDOW_START, previous.morningWindowStart()),
            times.getOrDefault(MORNING_WINDOW_END, previous.morningWindowEnd()),
            times.getOrDefault(AFTERNOON_WINDOW_START, previous.afternoonWindowStart()),
            times.getOrDefault(AFTERNOON_WINDOW_END, previous.afternoonWindowEnd()),
            graceDays.map(Duration::ofDays).orElse(previous.deletionGracePeriod()),
            retentionDays.map(Duration::ofDays).orElse(previous.draftRetention()),
            fee.orElse(previous.feeAmountPence()),
            previous.revision(), previous.updatedAt(), previous.updatedBy());
        requireOrdered(candidate);
        List<String> changed = ProcessSettings.FIELDS.stream()
            .filter(field -> !Objects.equals(previous.valueOf(field), candidate.valueOf(field)))
            .toList();
        if (changed.isEmpty()) {
            return previous;
        }
        ProcessSettings next = candidate.revised(Math.incrementExact(revision), AuditClock.now(), caller.name());
        repository.change(previous, next, subject, changed);
        audit.record(AuditEntry.of(AuditAction.PROCESS_SETTINGS_CHANGED, AuditActor.of(caller),
                                   AuditEntities.PROCESS_SETTINGS, SETTINGS_ID, null)
                         .withFields(changed),
                     List.of());
        return next;
    }

    /**
     * The whole row as it stands, read once, for a caller that needs several values from one revision (a Master's
     * email states both the processing window and the reminder interval). No capability check, no cache, unlocked.
     *
     * @throws IllegalStateException if the seeded row is missing; there is no default to fall back to
     */
    public ProcessSettings current() {
        return read(false);
    }

    /**
     * How long a Master has to give a direction before the referral is unassigned. No capability check: the
     * referral sweeps run for whoever's request triggers them. Unlocked, and joins the caller's transaction.
     *
     * @throws IllegalStateException if the seeded row is missing; there is no default to fall back to
     */
    public Duration processingWindow() {
        return read(false).processingWindow();
    }

    /** How often a Master is reminded of their undirected referrals. No capability check, no cache. */
    public Duration reminderInterval() {
        return read(false).reminderInterval();
    }

    /**
     * The most referrals that can be sent to Masters in one referral window, across all Masters. No capability check,
     * no cache.
     */
    public int windowCap() {
        return read(false).windowCap();
    }

    /**
     * The two daily referral windows, in {@link ReferralWindowTimes#ZONE}. No capability check, no cache.
     */
    public ReferralWindowTimes referralWindows() {
        return read(false).referralWindows();
    }

    /**
     * How long a confirmed application deletion stays restorable before anything permanent happens. Read on every
     * admission, which freezes it onto the request. No capability check, no cache.
     *
     * @throws IllegalStateException if the seeded row is missing; there is no default to fall back to
     */
    public Duration deletionGracePeriod() {
        return read(false).deletionGracePeriod();
    }

    /**
     * How long a citizen's draft is kept after a save. Read at each save, which stores the expiry it gives, so a change
     * applies to drafts saved afterwards only. No capability check, no cache.
     *
     * @throws IllegalStateException if the seeded row is missing; there is no default to fall back to
     */
    public Duration draftRetention() {
        return read(false).draftRetention();
    }

    /**
     * The citizen's application fee in whole pence, or empty while no Delivery Manager has set one, in which case no
     * payment may be started. Read when a payment starts, which freezes it onto the payment, so a change applies to
     * payments started afterwards only. No capability check, no cache.
     *
     * @throws IllegalStateException if the seeded row is missing; there is no default to fall back to
     */
    public Optional<Integer> feeAmountPence() {
        return read(false).fee();
    }

    /** Each window starts before it ends, and the morning one ends before the afternoon one starts. */
    private static void requireOrdered(ProcessSettings settings) {
        if (!settings.morningWindowStart().isBefore(settings.morningWindowEnd())) {
            throw invalid(MORNING_WINDOW_END, "The morning window must end after it starts.");
        }
        if (!settings.morningWindowEnd().isBefore(settings.afternoonWindowStart())) {
            throw invalid(AFTERNOON_WINDOW_START, "The afternoon window must start after the morning window ends.");
        }
        if (!settings.afternoonWindowStart().isBefore(settings.afternoonWindowEnd())) {
            throw invalid(AFTERNOON_WINDOW_END, "The afternoon window must end after it starts.");
        }
    }

    private static int whole(Map<String, Object> fields, String field, int min, int max, String message) {
        if (!(fields.get(field) instanceof Integer value) || value < min || value > max) {
            throw invalid(field, message);
        }
        return value;
    }

    private static Optional<Integer> optionalWhole(Map<String, Object> fields, String field, int min, int max,
                                                   String message) {
        return fields.containsKey(field) ? Optional.of(whole(fields, field, min, max, message)) : Optional.empty();
    }

    /** V40 seeds the row and nothing deletes it, so its absence is an error and never a default. */
    private ProcessSettings read(boolean lock) {
        return repository.read(lock).orElseThrow(() -> new IllegalStateException(
            "The process settings row is missing; V40 seeds it and nothing deletes it."));
    }

    private static InvalidInputError invalid(String field, String message) {
        return new InvalidInputError(message, List.of(new FieldError(field, message)));
    }
}
