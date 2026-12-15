package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.entity.enums.ConfirmationOutcome;
import uk.gov.hmcts.reform.deedpoll.entity.enums.MasterDecision;
import uk.gov.hmcts.reform.deedpoll.entity.enums.Urgency;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Shape validation for the three referral payloads: a caseworker's create, a judge's direction, and the
 * applicant's answer to the confirmation email as a caseworker records it.
 *
 * <p><strong>Not a port.</strong> Referrals are new behaviour, so like {@code SavedQuerySchemas} -- and
 * unlike {@code DeedPollSchemas}, {@code NoteSchemas} and {@code WitnessSchemas} -- there is no
 * {@code reference/ts} schema behind this one and none to look for.
 *
 * <p>There is no update parse, and that is the shape of the feature rather than a gap. A referral is not
 * edited in place: amending one is withdrawing it and raising another, and a direction is recorded once and
 * confirmed before it arrives, so the only writes that carry a body are the create, the direction and the
 * confirmation. Withdrawal and closure are sub-resources with no payload at all.
 *
 * <p><strong>Every refusal is reported at once</strong>, as {@code SavedQuerySchemas} reports them: a
 * payload with no reasons <em>and</em> an urgent referral that does not say why comes back naming both,
 * rather than costing the caseworker a round trip per mistake.
 *
 * <p><strong>Two rules here are conditional, and both are conditional on another field of the same
 * payload</strong> -- which is why they live here and not on the entity, where a database constraint would
 * have to be relaxed for the backfill:
 *
 * <ul>
 *   <li>{@link #NOTES} is required when {@link ReferralReason#Other} is among the reasons. "Other" with no
 *       explanation is the one selection that tells the judiciary nothing.</li>
 *   <li>{@link #URGENCY_REASON} is required when {@link #URGENCY} is {@link Urgency#Urgent}, so an urgent
 *       referral always says why it jumped the queue.</li>
 * </ul>
 *
 * <p>A backfilled referral satisfies neither and is stored anyway: it comes from
 * {@code V7__backfill_referrals.sql}, not from here, and its empty reason set is flagged {@code migrated}
 * rather than validated into something invented.
 *
 * <p>Unknown keys are stripped rather than reported, as elsewhere: only the names below are read, and
 * {@link CreateReferralInput} has nowhere to put anything else -- notably {@code state}, {@code migrated}
 * and any target judge.
 */
public final class ReferralSchemas {

    private static final String MUST_BE_TEXT = " must be text";
    private static final String ONE_OF = ". One of ";

    /**
     * {@link #NOTES}' cap.
     *
     * <p>The column is unbounded {@code text}, so this is not the database's limit -- it is
     * {@code NoteForm.MAX_NOTE_LENGTH}'s. Raising a referral writes a note onto the case timeline that
     * quotes this text, and that note's column <em>is</em> bounded, so without a cap here a long enough
     * referral would be refused by the notes validator half way through a write that had already stored the
     * referral. {@link ReferralNotes} is where the two are held to agree.
     */
    public static final int MAX_NOTES_LENGTH = 1000;

    /**
     * {@link #URGENCY_REASON}'s cap, narrower because it answers one question.
     */
    public static final int MAX_URGENCY_REASON_LENGTH = 500;

    /**
     * {@link #DIRECTIONS_TEXT}'s cap, the widest of the three.
     *
     * <p>The column is unbounded {@code text}, so this is not the database's limit either -- but unlike
     * {@link #MAX_NOTES_LENGTH} it is not another validator's limit in disguise. Recording a direction does
     * write a case note, and this number is twice what {@code NoteForm.MAX_NOTE_LENGTH} allows precisely so
     * that note may not quote the text: {@link ReferralNotes#directionRecorded} summarises the decision and
     * the Gazette answer and points at the referral for the rest, because a note quoting a direction this long
     * would be refused half way through a write that had already stored it. It is a bound for the sake of
     * having one: an unbounded
     * text field on a public route is a way of storing a megabyte through a form, and the direction on a deed
     * poll referral is a paragraph or two of what the judge requires.
     */
    public static final int MAX_DIRECTIONS_LENGTH = 4000;

    /**
     * {@link #NOTE}'s cap, the same number {@link #MAX_NOTES_LENGTH} is and for the same reason rather than by
     * coincidence.
     *
     * <p>The column this text reaches is {@code deedpoll_notes}, which <em>is</em> bounded: recording a
     * confirmation writes a case note that quotes the caseworker's words, so without a cap here a long enough
     * note would be refused by the notes validator half way through a write that had already recorded the
     * outcome. {@link ReferralNotes#confirmationRecorded} is where the two are held to agree, and
     * {@code ReferralNotesTest} pins the worst case.
     */
    public static final int MAX_CONFIRMATION_NOTE_LENGTH = 1000;

    /** The summary every create refusal from this class carries; the per-field detail is in the errors. */
    private static final String INVALID_REFERRAL = "Referral is not valid";

    /** The summary every direction refusal carries, distinct because they are two different payloads. */
    private static final String INVALID_DIRECTION = "Direction is not valid";

    /** The summary every confirmation refusal carries, distinct for the reason the direction's is. */
    private static final String INVALID_CONFIRMATION = "Confirmation is not valid";

    private static final String REASONS = "reasons";

    /** The minor's details that cannot both be true of one application, as the Masters listed them in pairs. */
    private static final List<List<ReferralReason>> CONTRADICTORY_MINOR_DETAILS = List.of(
        List.of(ReferralReason.MinorParentalConsent, ReferralReason.MinorNoParentalConsent),
        List.of(ReferralReason.MinorStepparentConsent, ReferralReason.MinorNoStepparentConsent),
        List.of(ReferralReason.MinorAged16Or17Consented, ReferralReason.MinorAged16Or17NotConsented));
    /** The Masters-list entry a referral is assigned to on a reassignment (plan D2); the create takes none (F1). */
    public static final String MASTER_ID = "masterId";

    /**
     * Every refusal of a {@link #MASTER_ID}, here and in {@code ReferralService.assign}, says this.
     */
    public static final String SELECT_A_MASTER = "Select a Master who is available";

    /** The batch send's one key (plan F1): the referral-to-Master pairs. */
    public static final String ALLOCATIONS = "allocations";

    /** An allocation's referral. */
    public static final String REFERRAL_ID = "referralId";

    /** The summary every refusal of a send's shape carries. */
    static final String INVALID_SEND = "Referrals to send are not valid";

    static final String CHOOSE_REFERRALS = "Choose at least one referral to send";

    static final String SELECT_A_REFERRAL = "Select a referral to send";

    static final String SENT_TWICE = "This referral is in the send more than once";

    static final String ALLOCATION_SHAPE = "Each entry names a referralId and a masterId";

    private static final String NOTES = "notes";
    private static final String URGENCY = "urgency";
    private static final String URGENCY_REASON = "urgencyReason";
    private static final String DECISION = "decision";
    private static final String DIRECTIONS_TEXT = "directionsText";
    private static final String CHANGES_TO_STANDARD_PUBLICATION = "changesToStandardPublication";
    private static final String OUTCOME = "outcome";
    private static final String NOTE = "note";

    private ReferralSchemas() {
    }

    /**
     * Validates a create payload.
     *
     * <p>{@link #REASONS} is the only required field of its own accord; {@link #NOTES} and
     * {@link #URGENCY_REASON} become required through the other two. {@link #URGENCY} defaults to
     * {@link Urgency#Normal} rather than being demanded, because most referrals are not urgent and a
     * required field whose usual answer is the default is a field every caller fills in without reading.
     *
     * @throws InvalidInputError with one entry per offending field
     */
    public static CreateReferralInput parseCreateReferral(Map<String, Object> raw) {
        List<FieldError> errors = new ArrayList<>();

        List<ReferralReason> reasons = reasons(raw, errors);
        Optional<String> notes = boundedText(raw, NOTES, MAX_NOTES_LENGTH, errors);
        Urgency urgency = urgency(raw, errors).orElse(Urgency.Normal);
        Optional<String> urgencyReason =
            boundedText(raw, URGENCY_REASON, MAX_URGENCY_REASON_LENGTH, errors);

        // Checked after the fields they depend on, and only where those fields were themselves acceptable:
        // demanding an explanation for a reason that was misspelled would name a second field the caller
        // cannot act on until they have fixed the first.
        if (reasons.contains(ReferralReason.Other) && notes.isEmpty()) {
            errors.add(new FieldError(NOTES, NOTES + " is required when " + ReferralReason.Other
                + " is among the " + REASONS));
        }
        if (urgency == Urgency.Urgent && urgencyReason.isEmpty()) {
            errors.add(new FieldError(URGENCY_REASON, URGENCY_REASON + " is required when " + URGENCY
                + " is " + Urgency.Urgent));
        }
        minorDetails(reasons, errors);

        refuseIfAny(INVALID_REFERRAL, errors);
        return new CreateReferralInput(reasons, notes, urgency, urgencyReason);
    }

    /**
     * Validates the body of a reassignment: {@code masterId}, required, as a Masters-list entry id. Whether that
     * entry exists and is available is the service's question, answered in the same words.
     */
    public static UUID parseAssignment(Map<String, Object> raw) {
        List<FieldError> errors = new ArrayList<>();
        Optional<UUID> masterId = masterId(raw, errors);
        refuseIfAny(SELECT_A_MASTER, errors);
        return masterId.orElseThrow();
    }

    /**
     * Validates the body of a batch send (plan F1): {@code allocations}, an array of 1 to {@code max} entries, each
     * {@code {referralId, masterId}}, with no {@code referralId} twice. Each refusal names its entry
     * ({@code allocations[2].masterId}), and a later copy of a referral is the one refused. Whether each referral is
     * waiting and each Master available is the service's question; unknown keys are ignored, as everywhere here.
     *
     * @param max the most entries one send may carry: the cap's published maximum
     */
    public static List<ReferralAllocation> parseSend(Map<String, Object> raw, int max) {
        List<FieldError> errors = new ArrayList<>();
        if (!(raw.get(ALLOCATIONS) instanceof List<?> entries) || entries.isEmpty()) {
            errors.add(new FieldError(ALLOCATIONS, CHOOSE_REFERRALS));
            refuseIfAny(INVALID_SEND, errors);
            return List.of();
        }
        if (entries.size() > max) {
            errors.add(new FieldError(ALLOCATIONS, "Send at most " + max + " referrals at once"));
            refuseIfAny(INVALID_SEND, errors);
        }

        List<ReferralAllocation> allocations = new ArrayList<>();
        Set<UUID> seen = new HashSet<>();
        for (int i = 0; i < entries.size(); i++) {
            String path = ALLOCATIONS + "[" + i + "]";
            parseAllocation(entries.get(i), path, seen, errors).ifPresent(allocations::add);
        }
        refuseIfAny(INVALID_SEND, errors);
        return List.copyOf(allocations);
    }

    private static Optional<ReferralAllocation> parseAllocation(
        Object raw, String path, Set<UUID> seen, List<FieldError> errors
    ) {
        if (!(raw instanceof Map<?, ?> entry)) {
            errors.add(new FieldError(path, ALLOCATION_SHAPE));
            return Optional.empty();
        }
        Optional<UUID> referralId = entry.get(REFERRAL_ID) instanceof String text
            ? uuid(text.trim()) : Optional.empty();
        Optional<UUID> masterId = entry.get(MASTER_ID) instanceof String text
            ? uuid(text.trim()) : Optional.empty();
        String referralPath = path + "." + REFERRAL_ID;
        if (referralId.isEmpty()) {
            errors.add(new FieldError(referralPath, SELECT_A_REFERRAL));
        } else if (!seen.add(referralId.get())) {
            errors.add(new FieldError(referralPath, SENT_TWICE));
        }
        if (masterId.isEmpty()) {
            errors.add(new FieldError(path + "." + MASTER_ID, SELECT_A_MASTER));
        }
        if (referralId.isPresent() && masterId.isPresent()) {
            return Optional.of(new ReferralAllocation(referralId.get(), masterId.get()));
        }
        return Optional.empty();
    }

    /**
     * {@code masterId} as a UUID, or one error on it: absent, null, not a string and malformed alike.
     */
    private static Optional<UUID> masterId(Map<String, Object> raw, List<FieldError> errors) {
        Optional<UUID> id = raw.get(MASTER_ID) instanceof String text ? uuid(text.trim()) : Optional.empty();
        if (id.isEmpty()) {
            // The same sentence as an unknown entry: either way, the caseworker chooses again.
            errors.add(new FieldError(MASTER_ID, SELECT_A_MASTER));
        }
        return id;
    }

    private static Optional<UUID> uuid(String text) {
        try {
            return Optional.of(UUID.fromString(text));
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    /**
     * The minor's details beneath {@link ReferralReason#Minor} (Master Sullivan's feedback, Steve, 2026-10-27): each
     * is accepted only beside {@code Minor}, and no referral may carry both halves of a contradictory pair.
     *
     * <p>All three refusals are on {@link #REASONS}, the one control they belong to, and the first is that
     * {@code Minor} needs at least one detail: the Masters asked always to be told what kind of minor's application
     * it is. Admin has required one since its item C; this api accepted {@code Minor} alone for that one release.
     * A referral raised before then keeps its bare {@code Minor}, because the rule is checked only on a create.
     */
    private static void minorDetails(List<ReferralReason> reasons, List<FieldError> errors) {
        List<ReferralReason> details = reasons.stream().filter(ReferralReason::isMinorDetail).toList();
        if (details.isEmpty() && reasons.contains(ReferralReason.Minor)) {
            errors.add(new FieldError(REASONS, REASONS + " names " + ReferralReason.Minor
                + " without saying what applies to the minor's application: name at least one of "
                + Arrays.stream(ReferralReason.values()).filter(ReferralReason::isMinorDetail).map(Enum::name)
                    .collect(Collectors.joining(", "))));
        }
        if (!details.isEmpty() && !reasons.contains(ReferralReason.Minor)) {
            String named = details.stream().map(Enum::name).collect(Collectors.joining(", "));
            errors.add(new FieldError(REASONS, REASONS + " names a minor's detail (" + named + ") without "
                + ReferralReason.Minor));
        }
        CONTRADICTORY_MINOR_DETAILS.stream()
            .filter(reasons::containsAll)
            .forEach(pair -> errors.add(new FieldError(REASONS, REASONS + " cannot name both " + pair.get(0)
                + " and " + pair.get(1))));
    }

    /**
     * Validates a judge's direction.
     *
     * <p>{@link #DECISION} is always required. {@link #CHANGES_TO_STANDARD_PUBLICATION} is required when the decision
     * is {@code Approved}; on {@code Rejected} it is not read, any value sent is discarded and the result carries
     * null (the applicant is contacted first, so the question is not asked). If the decision is missing or invalid
     * the answer is still checked. Neither has a default. A direction with no decision is not a direction, and the
     * Gazette answer is a decision
     * the judge makes rather than a preference with an obvious answer -- <strong>defaulting it either way
     * would silently make the choice on their behalf</strong>, in one direction publishing a change that was
     * to stay private and in the other withholding one the public notice depends on. Neither is derived from
     * the caseworker's referral reasons. The pre-2026-10-27 {@code publishToGazette} is no longer read: it is
     * stripped as any unknown key is, so a body that sends only it is refused for want of the answer.
     *
     * <p>{@link #DIRECTIONS_TEXT} is bounded, and optional on a standard publication: an approval that needs no
     * comment is a real answer, so a judge is not made to type one. <strong>It is required when there are changes
     * to the standard publication</strong>, because "Yes" alone does not say whether to publish nothing or only
     * the last name, and the direction text is the one place that does.
     *
     * <p>There is no field here for the referral, its state, the deciding judge or the date. Each is either the
     * path, the transition, the token or the clock -- see {@link DirectionInput}.
     *
     * @throws InvalidInputError with one entry per offending field, every failure at once
     */
    public static DirectionInput parseDirection(Map<String, Object> raw) {
        List<FieldError> errors = new ArrayList<>();

        Optional<MasterDecision> decision = decision(raw, errors);
        Optional<String> directionsText = boundedText(raw, DIRECTIONS_TEXT, MAX_DIRECTIONS_LENGTH, errors);
        // A rejection takes no Gazette answer: the applicant is first asked whether to proceed, so a publication
        // answer means nothing. Without a valid decision we cannot know it is not needed, so it is still checked.
        boolean rejected = decision.filter(d -> d == MasterDecision.Rejected).isPresent();
        Optional<Boolean> changes = rejected ? Optional.empty() : gazette(raw, errors);
        boolean directionsRefused = errors.stream().anyMatch(error -> DIRECTIONS_TEXT.equals(error.field()));
        if (changes.orElse(false) && directionsText.isEmpty() && !directionsRefused) {
            errors.add(new FieldError(DIRECTIONS_TEXT, DIRECTIONS_TEXT
                + " is required when there are changes to the standard publication in the Gazette: say whether"
                + " to publish nothing, or what to publish"));
        }

        refuseIfAny(INVALID_DIRECTION, errors);
        // Both are present once nothing was refused, so the gets cannot throw -- and reading them here rather
        // than defaulting them is what makes that true: an absent required field is an error above, not a
        // value invented below.
        // On a rejection any answer sent was discarded above and the stored answer is null.
        return new DirectionInput(decision.orElseThrow(), directionsText, rejected ? null : changes.orElseThrow());
    }

    /**
     * Validates the applicant's answer to the confirmation email.
     *
     * <p>{@link #OUTCOME} is required and has no default: the two answers mean opposite things -- one wants the
     * deed enrolled knowing it will be published, the other wants a refund -- so defaulting either way would
     * record an answer on the applicant's behalf. {@link #NOTE} is optional and bounded, because the outcome is
     * the fact and the note is context.
     *
     * <p><strong>There is no field for when the reply arrived, who recorded it, or anything about the case's
     * dates.</strong> Each is the clock, the token, or a separate act by the caseworker -- see
     * {@link ConfirmationInput}.
     *
     * @throws InvalidInputError with one entry per offending field, every failure at once
     */
    public static ConfirmationInput parseConfirmation(Map<String, Object> raw) {
        List<FieldError> errors = new ArrayList<>();

        Optional<ConfirmationOutcome> outcome = outcome(raw, errors);
        Optional<String> note = boundedText(raw, NOTE, MAX_CONFIRMATION_NOTE_LENGTH, errors);

        refuseIfAny(INVALID_CONFIRMATION, errors);
        // Present once nothing was refused, so the get cannot throw -- an absent required field is an error
        // above rather than a value invented here.
        return new ConfirmationInput(outcome.orElseThrow(), note);
    }

    /**
     * The applicant's answer by name, required.
     *
     * <p>Matched exactly and against the member names, for the reason a decision and a referral reason are: the
     * names are the wire form and the stored form at once, because the column is the {@code "ConfirmationOutcome"}
     * Postgres type those names spell -- so accepting {@code "confirmed"} here would send Postgres a label it does
     * not have.
     *
     * <p>Absent and explicitly null take the same message, as a decision's do: neither is an answer anybody could
     * act on, and what the caller has to do about it is identical.
     */
    private static Optional<ConfirmationOutcome> outcome(Map<String, Object> raw, List<FieldError> errors) {
        Object value = raw.get(OUTCOME);
        if (value == null) {
            errors.add(new FieldError(OUTCOME, OUTCOME + " is required to record a confirmation. One of "
                + members(ConfirmationOutcome.values())));
            return Optional.empty();
        }
        if (!(value instanceof String name)) {
            errors.add(new FieldError(OUTCOME, OUTCOME + MUST_BE_TEXT));
            return Optional.empty();
        }
        String trimmed = name.trim();
        return Arrays.stream(ConfirmationOutcome.values())
            .filter(candidate -> candidate.name().equals(trimmed))
            .findFirst()
            .or(() -> {
                errors.add(new FieldError(OUTCOME, OUTCOME + " names no confirmation outcome: " + quoted(trimmed)
                    + ONE_OF + members(ConfirmationOutcome.values())));
                return Optional.empty();
            });
    }

    // --- the direction ---

    /**
     * The decision by name, required.
     *
     * <p>Matched exactly and against the ported {@link MasterDecision} names, for the reason a referral reason
     * is: the names are the wire form and the stored form at once, because the column is the Postgres enum
     * those names spell, so accepting {@code "approved"} here would send Postgres a label it does not have.
     */
    private static Optional<MasterDecision> decision(Map<String, Object> raw, List<FieldError> errors) {
        Object value = raw.get(DECISION);
        if (value == null) {
            // Absent and explicitly null take the same message: neither is a direction anybody could action.
            errors.add(new FieldError(DECISION, DECISION + " is required to record a direction. One of "
                + members(MasterDecision.values())));
            return Optional.empty();
        }
        if (!(value instanceof String name)) {
            errors.add(new FieldError(DECISION, DECISION + MUST_BE_TEXT));
            return Optional.empty();
        }
        String trimmed = name.trim();
        return Arrays.stream(MasterDecision.values())
            .filter(candidate -> candidate.name().equals(trimmed))
            .findFirst()
            .or(() -> {
                errors.add(new FieldError(DECISION, DECISION + " names no decision: " + quoted(trimmed)
                    + ONE_OF + members(MasterDecision.values())));
                return Optional.empty();
            });
    }

    /**
     * The Master's Gazette answer, {@link #CHANGES_TO_STANDARD_PUBLICATION}, required and never coerced.
     *
     * <p>Refused rather than read truthily, as a saved query's {@code shared} is and for a sharper version of
     * the same reason: publication puts the applicant's former and new names in a public notice, so a
     * {@code "false"} string quietly read as true is a disclosure that cannot be taken back.
     */
    private static Optional<Boolean> gazette(Map<String, Object> raw, List<FieldError> errors) {
        Object value = raw.get(CHANGES_TO_STANDARD_PUBLICATION);
        if (value instanceof Boolean set) {
            return Optional.of(set);
        }
        if (value == null) {
            errors.add(new FieldError(CHANGES_TO_STANDARD_PUBLICATION, CHANGES_TO_STANDARD_PUBLICATION
                + " is required: whether anything changes about the standard publication in the London Gazette is"
                + " the judge's decision and has no default"));
            return Optional.empty();
        }
        errors.add(new FieldError(CHANGES_TO_STANDARD_PUBLICATION, CHANGES_TO_STANDARD_PUBLICATION
            + " must be true or false"));
        return Optional.empty();
    }

    // --- reasons ---

    /**
     * The reasons as enum members, de-duplicated, in the order the caller sent them.
     *
     * <p>De-duplicated rather than refused: a multi-select posting the same box twice is a client bug with
     * one obvious correct reading, and the stored array is a set in everything but type. Order is kept so a
     * round trip renders the checkboxes as the caseworker ticked them.
     *
     * @return the reasons, or an empty list with the reason recorded -- so the {@code Other} rule below sees
     *     no {@code Other} in a payload it could not read
     */
    private static List<ReferralReason> reasons(Map<String, Object> raw, List<FieldError> errors) {
        Object value = raw.get(REASONS);
        if (value == null) {
            // Absent and explicitly null take the same message: what the caller has to do about it is
            // identical, and neither is a referral anybody could act on.
            errors.add(new FieldError(REASONS, REASONS + " must name at least one reason for the referral"));
            return List.of();
        }
        Optional<List<String>> wire = wireStrings(value);
        if (wire.isEmpty()) {
            errors.add(new FieldError(REASONS, REASONS + " must be a list of text"));
            return List.of();
        }
        if (wire.get().isEmpty()) {
            errors.add(new FieldError(REASONS, REASONS + " must name at least one reason for the referral"));
            return List.of();
        }

        LinkedHashSet<ReferralReason> accepted = new LinkedHashSet<>();
        for (String name : wire.get()) {
            reason(name.trim(), errors).ifPresent(accepted::add);
        }
        return List.copyOf(accepted);
    }

    /**
     * One reason by name, or empty with the unknown name quoted back.
     *
     * <p>Matched exactly rather than case-insensitively. The names are the wire form <em>and</em> the stored
     * form -- see {@link ReferralReason} -- so accepting {@code "other"} here would store a value that no
     * later reader matches against the enum.
     */
    private static Optional<ReferralReason> reason(String name, List<FieldError> errors) {
        return Arrays.stream(ReferralReason.values())
            .filter(candidate -> candidate.name().equals(name))
            .findFirst()
            .or(() -> {
                errors.add(new FieldError(REASONS, REASONS + " names no referral reason: " + quoted(name)
                    + ONE_OF + members(ReferralReason.values())));
                return Optional.empty();
            });
    }

    // --- urgency ---

    /**
     * The urgency, or empty for absent -- which the caller reads as {@link Urgency#Normal}.
     *
     * <p>The enum is reused rather than a "Standard/Urgent" synonym being minted: {@link Urgency#Normal} is
     * the existing member and means the same thing, and the label a service displays is that service's
     * choice. Refused rather than coerced for an unknown value, for the reason a saved query's
     * {@code shared} flag is: silently reading it as {@code Normal} would drop the one signal that gets a
     * referral looked at today.
     */
    private static Optional<Urgency> urgency(Map<String, Object> raw, List<FieldError> errors) {
        Object value = raw.get(URGENCY);
        if (value == null) {
            return Optional.empty();
        }
        if (!(value instanceof String name)) {
            errors.add(new FieldError(URGENCY, URGENCY + MUST_BE_TEXT));
            return Optional.empty();
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }
        return Arrays.stream(Urgency.values())
            .filter(candidate -> candidate.name().equals(trimmed))
            .findFirst()
            .or(() -> {
                errors.add(new FieldError(URGENCY, URGENCY + " names no urgency: " + quoted(trimmed)
                    + ONE_OF + members(Urgency.values())));
                return Optional.empty();
            });
    }

    // --- notes and urgencyReason: optional bounded text, where blank means none ---

    /**
     * An optional text field, trimmed, absent when the caller sent nothing or sent only whitespace.
     *
     * <p>Blank becomes absent rather than an empty string, as it does for a saved query's description, and
     * here it is what makes the two conditional rules above work: {@code notes: "   "} must not satisfy
     * {@code Other}, because a stored explanation of nothing reads as an explanation until somebody opens
     * it.
     */
    private static Optional<String> boundedText(
        Map<String, Object> raw, String field, int maxLength, List<FieldError> errors) {

        Object value = raw.get(field);
        if (value == null) {
            return Optional.empty();
        }
        if (!(value instanceof String text)) {
            errors.add(new FieldError(field, field + MUST_BE_TEXT));
            return Optional.empty();
        }
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return Optional.empty();
        }
        if (trimmed.length() > maxLength) {
            errors.add(new FieldError(field, field + " must be " + maxLength + " characters or fewer"));
            return Optional.empty();
        }
        return Optional.of(trimmed);
    }

    /**
     * The value as a list of strings, or empty if it is not one.
     *
     * <p>A bare string is refused rather than read as a single reason, exactly as a saved query's conditions
     * are: a client sending one reason would otherwise post a different shape from one sending two, and
     * every reader would then have to handle both.
     */
    private static Optional<List<String>> wireStrings(Object value) {
        return switch (value) {
            case Collection<?> collection -> stringElements(collection);
            case Object[] array -> stringElements(List.of(array));
            case null, default -> Optional.empty();
        };
    }

    private static Optional<List<String>> stringElements(Collection<?> raw) {
        List<String> strings = new ArrayList<>();
        for (Object element : raw) {
            if (!(element instanceof String name)) {
                return Optional.empty();
            }
            strings.add(name);
        }
        return Optional.of(List.copyOf(strings));
    }

    private static void refuseIfAny(String summary, List<FieldError> errors) {
        if (!errors.isEmpty()) {
            throw new InvalidInputError(summary, errors);
        }
    }

    /** The acceptable values, listed in the refusal so a client does not have to hold the enum. */
    private static String members(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.joining(", "));
    }

    /** A caller's token, quoted and truncated, safe to put in a message. */
    private static String quoted(String token) {
        int maxQuoted = 60;
        String bounded = token.length() <= maxQuoted ? token : token.substring(0, maxQuoted) + "…";
        return "'" + bounded + "'";
    }
}
