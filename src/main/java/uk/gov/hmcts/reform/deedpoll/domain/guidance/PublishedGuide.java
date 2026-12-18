package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * One guide's published version, whole: what a reader page shows. Never a draft.
 *
 * @param publishedAt null for version 1, the seeded original guidance
 */
public record PublishedGuide(String slug, int version, LocalDateTime publishedAt, GuideContent content) {

    public PublishedGuide {
        Objects.requireNonNull(slug);
        Objects.requireNonNull(content);
    }
}
