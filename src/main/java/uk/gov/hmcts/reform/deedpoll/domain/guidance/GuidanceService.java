package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import org.springframework.stereotype.Service;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.repository.GuidanceRepository;

import java.util.List;

/**
 * The staff guidance (plan 20261218-guidance-editing). The reads here serve the published version of each of the 20
 * seeded guides to any member of the caller's area (decision 3); a draft is never read by them.
 *
 * <p>The 20 seeded slugs are the whole set: an unknown slug is 404, in the same words on every route.
 */
@Service
public class GuidanceService {

    static final String NO_SUCH_GUIDE = "No such guide";

    private final GuidanceRepository repository;

    public GuidanceService(GuidanceRepository repository) {
        this.repository = repository;
    }

    /** Every guide's published title, summary and version, ordered by slug. */
    public List<GuideSummary> listPublished(CurrentUser caller, GuideReaders readers) {
        caller.requireAnyRole(readers.roles());
        return repository.listPublished();
    }

    /** One guide's published version, whole. */
    public PublishedGuide published(CurrentUser caller, GuideReaders readers, String slug) {
        caller.requireAnyRole(readers.roles());
        return repository.findPublished(slug).orElseThrow(() -> new NotFoundError(NO_SUCH_GUIDE));
    }
}
