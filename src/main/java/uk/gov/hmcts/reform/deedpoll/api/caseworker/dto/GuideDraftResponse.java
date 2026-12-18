package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideDraft;

import java.time.LocalDateTime;
import java.util.List;

/**
 * A guide's draft, as its editors read it (plan 20261218-guidance-editing, decisions 5, 8 and 9). Who last saved it
 * by name only, never by subject.
 */
public record GuideDraftResponse(
    String slug,
    @Schema(description = "The draft's revision: 0 when it was started, one more on every save that changes it. "
        + "Send it back on a save, publish, discard or restore; a stale one returns 409.") int revision,
    String title,
    String summary,
    List<GuideBlockResponse> blocks,
    @Schema(description = "The version a restore copied into this draft, published with the next version; null "
        + "when none was.", nullable = true) Integer restoredFrom,
    @Schema(description = "When the draft was started or last changed.") LocalDateTime updatedAt,
    @Schema(description = "Who started or last changed the draft, by display name.") String updatedByName) {

    public static GuideDraftResponse from(GuideDraft draft) {
        return new GuideDraftResponse(draft.slug(), draft.revision(), draft.content().title(),
            draft.content().summary(), draft.content().blocks().stream().map(GuideBlockResponse::from).toList(),
            draft.restoredFrom(), draft.updatedAt(), draft.updatedByName());
    }
}
