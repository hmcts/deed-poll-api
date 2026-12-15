package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The set of spreadsheets a batch was sent in, and the Notify template that labels them. Every new batch is
 * {@link #THREE_SHEETS}; {@link #FOUR_SHEETS} exists so a batch sent before the merge of the minor sheets is resent
 * exactly as it was sent, under the template whose placeholders match its files.
 */
public enum GazetteLayout {
    /** Batches sent from 2026-12-05 until the minor sheets were merged: today's order, adults referred first. */
    FOUR_SHEETS("gazette-four-sheets", List.of(GazetteGroup.ADULT_REFERRED, GazetteGroup.ADULT_NOT_REFERRED,
        GazetteGroup.MINOR_REFERRED, GazetteGroup.MINOR_NOT_REFERRED)),
    /** Every new batch: Adult, Adult referred, Minor. */
    THREE_SHEETS("gazette", List.of(GazetteGroup.ADULT_NOT_REFERRED, GazetteGroup.ADULT_REFERRED,
        GazetteGroup.MINORS));

    private final String templateKey;
    private final List<GazetteGroup> groups;

    GazetteLayout(String templateKey, List<GazetteGroup> groups) {
        this.templateKey = templateKey;
        this.groups = groups;
    }

    /**
     * The {@code notify.templates} key of the template whose placeholders are this layout's groups.
     */
    public String templateKey() {
        return templateKey;
    }

    /** The groups, in the order files are made, stored and listed and placeholders are personalised. */
    public List<GazetteGroup> groups() {
        return groups;
    }

    /**
     * The layout a batch's stored kinds were sent in: three-sheet if every kind is one of its groups, else four-sheet
     * if every kind is one of that layout's, else empty (none, a legacy or unknown kind, or a mix of the two layouts).
     * The adult kinds belong to both, so an adult-only batch reads as three-sheet; both templates label adult files
     * alike, and its Minor line then says, truly, that there are none.
     */
    public static Optional<GazetteLayout> of(Set<String> storedKinds) {
        if (storedKinds == null || storedKinds.isEmpty()) {
            return Optional.empty();
        }
        // Three-sheet is asked first, because the adult kinds alone satisfy both.
        return Stream.of(THREE_SHEETS, FOUR_SHEETS)
            .filter(layout -> storedKinds.stream().allMatch(layout::holds))
            .findFirst();
    }

    private boolean holds(String kind) {
        return groups.stream().anyMatch(group -> group.key().equals(kind));
    }
}
