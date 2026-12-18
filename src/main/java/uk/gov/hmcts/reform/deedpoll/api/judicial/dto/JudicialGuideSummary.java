package uk.gov.hmcts.reform.deedpoll.api.judicial.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideSummary;

import java.time.LocalDateTime;

/**
 * One guide's published version, without its blocks, as a Master reads it. Never who published it by
 * subject.
 */
public record JudicialGuideSummary(
    String slug,
    String title,
    String summary,
    @Schema(description = "The published version; 1 is the original guidance.") int version,
    @Schema(description = "When this version was published; null for version 1, the original guidance.",
        nullable = true) LocalDateTime publishedAt) {

    public static JudicialGuideSummary from(GuideSummary guide) {
        return new JudicialGuideSummary(guide.slug(), guide.title(), guide.summary(), guide.version(),
            guide.publishedAt());
    }
}
