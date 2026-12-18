package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideSummary;

import java.time.LocalDateTime;

/**
 * One guide's published version, without its blocks, as staff read it. Never who published it by subject.
 */
public record GuideSummaryResponse(
    String slug,
    String title,
    String summary,
    @Schema(description = "The published version; 1 is the original guidance.") int version,
    @Schema(description = "When this version was published; null for version 1, the original guidance.",
        nullable = true) LocalDateTime publishedAt) {

    public static GuideSummaryResponse from(GuideSummary guide) {
        return new GuideSummaryResponse(guide.slug(), guide.title(), guide.summary(), guide.version(),
            guide.publishedAt());
    }
}
