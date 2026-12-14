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

    /** The one field read-only on an online case, which submit writes as the payment id. */
    public static final String FEE_REFERENCE = "feeReference";

    private static final String REFUSAL =
        "The fee reference of an online application is its GOV.UK Pay payment ID and cannot be changed.";

    private static final List<String> READ_ONLY = List.of(FEE_REFERENCE);

    private OnlineCaseFields() {
    }

    /**
     * The fields staff may not change on this case: {@link #FEE_REFERENCE} for an online case, else none.
     */
    public static List<String> readOnly(boolean online) {
        return online ? READ_ONLY : List.of();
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
