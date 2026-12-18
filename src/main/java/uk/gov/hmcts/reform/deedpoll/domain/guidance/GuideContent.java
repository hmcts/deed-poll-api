package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * A guide's editable content: its title, its summary and its ordered blocks (plan 20261218-guidance-editing,
 * decision 1). A draft and a version both hold one.
 */
public record GuideContent(String title, String summary, List<GuideBlock> blocks) {

    /** The id every block is compared under, so two contents differing only in ids compare equal. */
    private static final UUID NO_ID = new UUID(0L, 0L);

    public GuideContent {
        Objects.requireNonNull(title);
        Objects.requireNonNull(summary);
        blocks = List.copyOf(blocks);
    }

    /**
     * Whether the two say the same thing: the title, the summary, and the blocks in order compared without their
     * ids, availability included. Publishing a draft that is the same as the published guide is refused on this.
     */
    public boolean sameAs(GuideContent other) {
        return title.equals(other.title) && summary.equals(other.summary)
            && withoutIds(blocks).equals(withoutIds(other.blocks));
    }

    /**
     * The names of the fields ({@code title}, {@code summary}, {@code blocks}) that differ from {@code before}, in
     * that order: what an audit entry records. With {@code ignoringIds}, blocks differing only in their ids are the
     * same, as {@link #sameAs} compares them.
     */
    public List<String> fieldsChangedFrom(GuideContent before, boolean ignoringIds) {
        List<String> changed = new ArrayList<>();
        if (!title.equals(before.title)) {
            changed.add(GuideContentRules.TITLE);
        }
        if (!summary.equals(before.summary)) {
            changed.add(GuideContentRules.SUMMARY);
        }
        boolean blocksSame = ignoringIds ? withoutIds(blocks).equals(withoutIds(before.blocks))
            : blocks.equals(before.blocks);
        if (!blocksSame) {
            changed.add(GuideContentRules.BLOCKS);
        }
        return changed;
    }

    private static List<GuideBlock> withoutIds(List<GuideBlock> blocks) {
        return blocks.stream().map(block -> block.withId(NO_ID)).toList();
    }
}
