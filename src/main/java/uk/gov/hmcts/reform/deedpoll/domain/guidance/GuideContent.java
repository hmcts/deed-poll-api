package uk.gov.hmcts.reform.deedpoll.domain.guidance;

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

    private static List<GuideBlock> withoutIds(List<GuideBlock> blocks) {
        return blocks.stream().map(block -> block.withId(NO_ID)).toList();
    }
}
