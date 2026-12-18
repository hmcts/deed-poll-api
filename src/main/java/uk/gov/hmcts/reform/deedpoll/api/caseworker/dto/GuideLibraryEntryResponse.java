package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.LibraryGuide;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.PublishedGuide;

import java.time.LocalDateTime;
import java.util.List;

/**
 * One guide in the editors' library: its published version, whole, and its draft or null. Never a subject.
 */
public record GuideLibraryEntryResponse(
    String slug,
    String title,
    String summary,
    @Schema(description = "The published version; 1 is the original guidance.") int version,
    @Schema(description = "When the published version was published; null for version 1, the original guidance.",
        nullable = true) LocalDateTime publishedAt,
    List<GuideBlockResponse> blocks,
    @Schema(description = "The guide's draft; null when it has none.", nullable = true) GuideDraftResponse draft) {

    public static GuideLibraryEntryResponse from(LibraryGuide guide) {
        PublishedGuide published = guide.published();
        return new GuideLibraryEntryResponse(published.slug(), published.content().title(),
            published.content().summary(), published.version(), published.publishedAt(),
            published.content().blocks().stream().map(GuideBlockResponse::from).toList(),
            guide.draft() == null ? null : GuideDraftResponse.from(guide.draft()));
    }
}
