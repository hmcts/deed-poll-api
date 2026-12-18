package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import java.time.LocalDateTime;

/**
 * One guide's published version, without its blocks: what the reader list shows.
 *
 * @param publishedAt null for version 1, the seeded original guidance
 */
public record GuideSummary(String slug, String title, String summary, int version, LocalDateTime publishedAt) {
}
