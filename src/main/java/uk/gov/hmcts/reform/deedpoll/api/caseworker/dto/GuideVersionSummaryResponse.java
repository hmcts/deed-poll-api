package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideVersionEntry;

import java.time.LocalDateTime;

/** One line of a guide's version history. Who published it by name only, never by subject. */
public record GuideVersionSummaryResponse(
    @Schema(description = "The version; 1 is the original guidance.") int version,
    @Schema(description = "When it was published; null for version 1, the original guidance.", nullable = true)
    LocalDateTime publishedAt,
    @Schema(description = "Who published it, by display name; null for version 1, the original guidance.",
        nullable = true) String publishedByName,
    @Schema(description = "The earlier version a restore copied into the draft this version was published from; "
        + "null when none was.", nullable = true) Integer restoredFrom) {

    public static GuideVersionSummaryResponse from(GuideVersionEntry entry) {
        return new GuideVersionSummaryResponse(entry.version(), entry.publishedAt(), entry.publishedByName(),
                                               entry.restoredFrom());
    }
}
