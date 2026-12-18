package uk.gov.hmcts.reform.deedpoll.api.judicial.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.PublishedGuide;

import java.time.LocalDateTime;
import java.util.List;

/** One guide's published version, whole, as a Master reads it. Never a draft, and never who published it by subject. */
public record JudicialGuide(
    String slug,
    String title,
    String summary,
    @Schema(description = "The published version; 1 is the original guidance.") int version,
    @Schema(description = "When this version was published; null for version 1, the original guidance.",
        nullable = true) LocalDateTime publishedAt,
    List<JudicialGuideBlock> blocks) {

    public static JudicialGuide from(PublishedGuide guide) {
        return new JudicialGuide(guide.slug(), guide.content().title(), guide.content().summary(), guide.version(),
                      guide.publishedAt(), guide.content().blocks().stream().map(JudicialGuideBlock::from).toList());
    }
}
