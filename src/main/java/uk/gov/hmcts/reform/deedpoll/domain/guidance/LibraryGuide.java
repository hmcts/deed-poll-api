package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import java.util.Objects;

/**
 * One guide as the editors' library shows it (plan 20261218-guidance-editing, decision 5): its published version and
 * its draft.
 *
 * @param draft null when the guide has none
 */
public record LibraryGuide(PublishedGuide published, GuideDraft draft) {

    public LibraryGuide {
        Objects.requireNonNull(published);
    }
}
