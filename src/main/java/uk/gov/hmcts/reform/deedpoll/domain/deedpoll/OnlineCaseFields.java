package uk.gov.hmcts.reform.deedpoll.domain.deedpoll;

import uk.gov.hmcts.reform.deedpoll.domain.FieldError;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The case fields staff may not change on an online case: one a citizen's submission created (Steve, 2026-12-09;
 * ADR-0015 in deed-poll-documentation).
 *
 * <p>Only {@code feeReference}, which submit writes as the GOV.UK Pay payment ID. The one statement of the rule: the
 * update path refuses through {@link #changes} and the case detail publishes {@link #readOnly} as
 * {@code readOnlyFields}, so admin draws exactly what the api refuses. Paper and admin-created cases have none.
 */
public final class OnlineCaseFields {

    /** Each read-only field and the sentence its refusal carries. */
    private static final Map<String, String> REFUSALS = Map.of("feeReference",
        "The fee reference of an online application is its GOV.UK Pay payment ID and cannot be changed.");

    /** Read-only on an online case. */
    public static final List<String> READ_ONLY = List.copyOf(REFUSALS.keySet());

    private OnlineCaseFields() {
    }

    /**
     * The fields staff may not change on this case: {@link #READ_ONLY} for an online case, else none.
     */
    public static List<String> readOnly(boolean online) {
        return online ? READ_ONLY : List.of();
    }

    /**
     * One error per read-only field the patch would change. Sending the stored value is no change and is accepted,
     * because admin's edit form sends every rendered text field back; an explicit null over a stored value is a
     * change. Compared as the field's writer would store it ({@code String.valueOf}).
     */
    static List<FieldError> changes(Map<String, Object> stored, DeedPollPatch patch) {
        return READ_ONLY.stream()
            .filter(patch::has)
            .filter(field -> !Objects.equals(asStored(patch.get(field)), stored.get(field)))
            .map(field -> new FieldError(field, REFUSALS.get(field)))
            .toList();
    }

    private static String asStored(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
