package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.PublishedGuide;

import java.time.LocalDateTime;
import java.util.List;

/** One guide's published version, whole, as staff read it. Never a draft, and never who published it by subject. */
public record GuideResponse(
    String slug,
    String title,
    String summary,
    @Schema(description = "The published version; 1 is the original guidance.") int version,
    @Schema(description = "When this version was published; null for version 1, the original guidance.",
        nullable = true) LocalDateTime publishedAt,
    List<GuideBlockResponse> blocks) {

    public static GuideResponse from(PublishedGuide guide) {
        return new GuideResponse(guide.slug(), guide.content().title(), guide.content().summary(), guide.version(),
                      guide.publishedAt(), guide.content().blocks().stream().map(GuideBlockResponse::from).toList());
    }
}
