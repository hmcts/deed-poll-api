package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * A guide's one draft (plan 20261218-guidance-editing, decisions 5, 8 and 9): its content, the revision every save,
 * publish, discard and restore checks, and who last saved it, by name only. The subject is stored and never read
 * back here, so it cannot reach a response.
 *
 * @param restoredFrom the version a restore copied, published with the next version; null when none was
 */
public record GuideDraft(String slug, int revision, GuideContent content, Integer restoredFrom,
                         LocalDateTime updatedAt, String updatedByName) {

    public GuideDraft {
        Objects.requireNonNull(slug);
        Objects.requireNonNull(content);
        Objects.requireNonNull(updatedAt);
        Objects.requireNonNull(updatedByName);
    }
}
