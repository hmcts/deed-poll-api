package uk.gov.hmcts.reform.deedpoll.domain.deedpoll;

import uk.gov.hmcts.reform.deedpoll.domain.FieldError;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The case fields staff may not change: those a citizen's submission writes (Steve, 2026-12-09; ADR-0015 in
 * deed-poll-documentation; plan 20261217-citizen-court-consideration, decision 3).
 *
 * <p>Two kinds. {@code feeReference}, which submit writes as the GOV.UK Pay payment ID, is read-only on an online case
 * only, and a write sending its stored value is no change. {@link #CITIZEN_ANSWERS}, what the citizen asked the court
 * to consider, are read-only on every case: no staff write body may name them at all ({@link #named}, refused by
 * {@link DeedPollSchemas}), because citizen submit is their one writer. The one statement of the rule: the write paths
 * refuse through {@link #changes} and {@link #named}, and the case detail publishes {@link #readOnly} as
 * {@code readOnlyFields}, so admin draws exactly what the api refuses.
 */
public final class OnlineCaseFields {

    /** The field read-only on an online case, which submit writes as the payment id. */
    public static final String FEE_REFERENCE = "feeReference";

    /** The ticked reasons (V69): null never asked, empty nothing to consider. */
    public static final String CITIZEN_CONSIDERATIONS = "citizenConsiderations";

    /** The citizen's "Tell us more" beside a reason (V69). */
    public static final String CITIZEN_CONSIDERATION_DETAILS = "citizenConsiderationDetails";

    /** Written by citizen submit alone, on any case; no staff write may name them. */
    public static final List<String> CITIZEN_ANSWERS = List.of(CITIZEN_CONSIDERATIONS, CITIZEN_CONSIDERATION_DETAILS);

    private static final String REFUSAL =
        "The fee reference of an online application is its GOV.UK Pay payment ID and cannot be changed.";

    private static final String CITIZEN_ANSWER_REFUSAL =
        "This is the applicant's own answer from their online application and cannot be changed.";

    private OnlineCaseFields() {
    }

    /**
     * The fields staff may not change on this case: {@link #FEE_REFERENCE} for an online case, then
     * {@link #CITIZEN_ANSWERS} on every case.
     */
    public static List<String> readOnly(boolean online) {
        List<String> fields = new ArrayList<>();
        if (online) {
            fields.add(FEE_REFERENCE);
        }
        fields.addAll(CITIZEN_ANSWERS);
        return List.copyOf(fields);
    }

    /**
     * An error for each {@link #CITIZEN_ANSWERS} field a staff write body names, whatever its value, null included.
     */
    static List<FieldError> named(Map<String, Object> raw) {
        return CITIZEN_ANSWERS.stream()
            .filter(raw::containsKey)
            .map(field -> new FieldError(field, CITIZEN_ANSWER_REFUSAL))
            .toList();
    }

    /**
     * An error if the patch would change the Fee reference. Sending the stored value is no change and is accepted,
     * because admin's edit form sends every rendered text field back; an explicit null over a stored value is a
     * change. Compared as the field's writer would store it ({@code String.valueOf}).
     */
    static List<FieldError> changes(Map<String, Object> stored, DeedPollPatch patch) {
        boolean changed = patch.has(FEE_REFERENCE)
            && !Objects.equals(asStored(patch.get(FEE_REFERENCE)), stored.get(FEE_REFERENCE));
        return changed ? List.of(new FieldError(FEE_REFERENCE, REFUSAL)) : List.of();
    }

    private static String asStored(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
