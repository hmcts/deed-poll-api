package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideVersion;

import java.time.LocalDateTime;
import java.util.List;

/** One version of a guide, whole, as its editors read it. Who published it by name only, never by subject. */
public record GuideVersionResponse(
    String slug,
    @Schema(description = "The version; 1 is the original guidance.") int version,
    String title,
    String summary,
    List<GuideBlockResponse> blocks,
    @Schema(description = "When it was published; null for version 1, the original guidance.", nullable = true)
    LocalDateTime publishedAt,
    @Schema(description = "Who published it, by display name; null for version 1, the original guidance.",
        nullable = true) String publishedByName,
    @Schema(description = "The earlier version a restore copied into the draft this version was published from; "
        + "null when none was.", nullable = true) Integer restoredFrom) {

    public static GuideVersionResponse from(GuideVersion version) {
        return new GuideVersionResponse(version.slug(), version.entry().version(), version.content().title(),
            version.content().summary(), version.content().blocks().stream().map(GuideBlockResponse::from).toList(),
            version.entry().publishedAt(), version.entry().publishedByName(), version.entry().restoredFrom());
    }
}
