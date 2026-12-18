package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import java.util.Objects;

/**
 * One version of a guide, whole, as its editors read it: its line of the history and its content.
 */
public record GuideVersion(String slug, GuideVersionEntry entry, GuideContent content) {

    public GuideVersion {
        Objects.requireNonNull(slug);
        Objects.requireNonNull(entry);
        Objects.requireNonNull(content);
    }
}
