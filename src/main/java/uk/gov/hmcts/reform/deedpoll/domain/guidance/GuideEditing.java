package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntities;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntry;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Capability;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.entity.AuditClock;
import uk.gov.hmcts.reform.deedpoll.repository.GuidanceRepository;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The editors' half of the staff guidance (plan 20261218-guidance-editing, decisions 5, 8, 9 and 11): the library,
 * and a guide's draft started, saved, discarded and published. Every operation needs {@link Capability#EDIT_GUIDANCE}
 * and checks it before it reads anything the caller sent.
 *
 * <p><strong>The clash check.</strong> Every write locks the guide's row and then its draft, {@code FOR UPDATE}, so
 * two writes to one guide queue. The draft's {@code revision} the caller read is compared under those locks, before
 * anything else about the body is judged: a stale revision is 409 even when the body says what the draft already
 * says, so an out-of-date editor is never told they saved. A save identical to the draft is then a no-op: no new
 * revision and no audit entry.
 *
 * <p>A guide's versions are read whole by its editors, and any of them may be restored as the draft: a copy of the
 * version, its block ids included, that remembers {@code restoredFrom} for the next publish. Restore never publishes,
 * so readers see nothing change until somebody publishes the draft. Its {@code revision} is the draft's, or
 * {@code null} when there is none, and any other answer is the same 409 as a stale save.
 *
 * <p>Attribution is the caller's subject and name, stored; responses carry the name only. Audit entries are on the
 * guide by slug and name fields only, never text: no case owns a guide, so a value could never be disposed with one.
 */
@Service
public class GuideEditing {

    public static final String REVISION = "revision";

    static final String NO_DRAFT = "This guide has no draft";
    static final String DRAFT_EXISTS = "This guide already has a draft. Open it from the library.";
    static final String STALE = "This draft has changed since you opened it. Reload the guide before saving.";
    static final String SAME_AS_PUBLISHED = "The draft is the same as the published guide.";
    static final String NO_SUCH_VERSION = "This guide has no such version";
    static final String RELOAD = "Reload the guide before saving.";

    private final GuidanceRepository repository;
    private final AuditTrail audit;

    public GuideEditing(GuidanceRepository repository, AuditTrail audit) {
        this.repository = repository;
        this.audit = audit;
    }

    /** Every guide's published version and its draft, ordered by slug. */
    @Transactional(readOnly = true)
    public List<LibraryGuide> library(CurrentUser caller) {
        caller.require(Capability.EDIT_GUIDANCE);
        return repository.library();
    }

    /** A new draft, a copy of the published version with its block ids; 409 when the guide has one already. */
    @Transactional
    public GuideDraft start(CurrentUser caller, String slug) {
        caller.require(Capability.EDIT_GUIDANCE);
        String subject = caller.requireUserId();
        int published = lockGuide(slug);
        if (repository.findDraftForUpdate(slug).isPresent()) {
            throw new ConflictError(DRAFT_EXISTS);
        }
        GuideContent content = publishedContent(slug, published);
        LocalDateTime now = now();
        repository.insertDraft(slug, content, null, now, subject, caller.name());
        record(caller, AuditAction.GUIDE_DRAFT_STARTED, slug, List.of());
        return new GuideDraft(slug, 0, content, null, now, caller.name());
    }

    /**
     * Replaces the draft's content whole with a body of {@code revision}, {@code title}, {@code summary} and
     * {@code blocks}, judged by {@link GuideContentRules#parse} against the draft's blocks.
     */
    @Transactional
    public GuideDraft save(CurrentUser caller, String slug, Map<String, Object> body) {
        caller.require(Capability.EDIT_GUIDANCE);
        final String subject = caller.requireUserId();
        int revision = revision(body.get(REVISION));
        Map<String, Object> contentBody = new LinkedHashMap<>(body);
        contentBody.remove(REVISION);
        lockGuide(slug);
        GuideDraft draft = currentDraft(slug, revision);
        GuideContent content = GuideContentRules.parse(contentBody, draft.content().blocks());
        List<String> changed = content.fieldsChangedFrom(draft.content(), false);
        if (changed.isEmpty()) {
            return draft;
        }
        int nextRevision = Math.incrementExact(revision);
        LocalDateTime now = now();
        if (!repository.updateDraft(slug, revision, nextRevision, content, now, subject, caller.name())) {
            throw new IllegalStateException("A locked guide draft changed under its lock");
        }
        record(caller, AuditAction.GUIDE_DRAFT_CHANGED, slug, changed);
        return new GuideDraft(slug, nextRevision, content, draft.restoredFrom(), now, caller.name());
    }

    /**
     * Discards the draft at {@code revision}, given as the query parameter's raw text.
     */
    @Transactional
    public void discard(CurrentUser caller, String slug, String revisionText) {
        caller.require(Capability.EDIT_GUIDANCE);
        caller.requireUserId();
        int revision = revisionParameter(revisionText);
        lockGuide(slug);
        currentDraft(slug, revision);
        repository.deleteDraft(slug);
        record(caller, AuditAction.GUIDE_DRAFT_DISCARDED, slug, List.of());
    }

    /**
     * Publishes the draft at the body's {@code revision} as the next version, carrying the draft's
     * {@code restoredFrom}, and deletes the draft. A draft that says what the published version says (blocks compared
     * without their ids) is refused, because a version that changes nothing would only clutter the history.
     */
    @Transactional
    public PublishedGuide publish(CurrentUser caller, String slug, Map<String, Object> body) {
        caller.require(Capability.EDIT_GUIDANCE);
        final String subject = caller.requireUserId();
        for (String key : body.keySet()) {
            if (!REVISION.equals(key)) {
                throw invalid(key, "Only revision may be supplied.");
            }
        }
        int revision = revision(body.get(REVISION));
        int published = lockGuide(slug);
        GuideDraft draft = currentDraft(slug, revision);
        GuideContent before = publishedContent(slug, published);
        if (draft.content().sameAs(before)) {
            throw new InvalidInputError(SAME_AS_PUBLISHED);
        }
        int next = Math.incrementExact(published);
        LocalDateTime now = now();
        repository.publish(slug, next, draft.content(), draft.restoredFrom(), now, subject, caller.name());
        repository.deleteDraft(slug);
        record(caller, AuditAction.GUIDE_PUBLISHED, slug, draft.content().fieldsChangedFrom(before, true));
        return new PublishedGuide(slug, next, now, draft.content());
    }

    /** A guide's versions, newest first, by name and never subject; 404 for a slug that is not one of the 20. */
    @Transactional(readOnly = true)
    public List<GuideVersionEntry> versions(CurrentUser caller, String slug) {
        caller.require(Capability.EDIT_GUIDANCE);
        List<GuideVersionEntry> versions = repository.listVersions(slug);
        if (versions.isEmpty()) {
            throw new NotFoundError(GuidanceService.NO_SUCH_GUIDE);
        }
        return versions;
    }

    /** One version of a guide, whole; 404 for an unknown slug or a version the guide does not have. */
    @Transactional(readOnly = true)
    public GuideVersion version(CurrentUser caller, String slug, String versionText) {
        caller.require(Capability.EDIT_GUIDANCE);
        Optional<GuideVersion> found = versionNumber(versionText)
            .flatMap(version -> repository.findVersionWhole(slug, version));
        if (found.isPresent()) {
            return found.get();
        }
        if (repository.findPublished(slug).isEmpty()) {
            throw new NotFoundError(GuidanceService.NO_SUCH_GUIDE);
        }
        throw new NotFoundError(NO_SUCH_VERSION);
    }

    /**
     * Makes the draft a copy of a version, starting the draft when there is none, with {@code restoredFrom} set to
     * that version. The body is {@code revision} alone: the draft's, or {@code null} when the guide has no draft.
     * Restoring the published version is allowed, and discards the draft's changes. Nothing is published.
     */
    @Transactional
    public GuideDraft restore(CurrentUser caller, String slug, String versionText, Map<String, Object> body) {
        caller.require(Capability.EDIT_GUIDANCE);
        final String subject = caller.requireUserId();
        for (String key : body.keySet()) {
            if (!REVISION.equals(key)) {
                throw invalid(key, "Only revision may be supplied.");
            }
        }
        if (!body.containsKey(REVISION)) {
            throw invalid(REVISION, RELOAD);
        }
        Integer revision = body.get(REVISION) == null ? null : revision(body.get(REVISION));
        int published = lockGuide(slug);
        GuideVersion restored = versionNumber(versionText)
            .flatMap(version -> repository.findVersionWhole(slug, version))
            .orElseThrow(() -> new NotFoundError(NO_SUCH_VERSION));
        Optional<GuideDraft> draft = repository.findDraftForUpdate(slug);
        if (!Objects.equals(draft.map(GuideDraft::revision).orElse(null), revision)) {
            throw new ConflictError(STALE);
        }
        GuideContent content = restored.content();
        int version = restored.entry().version();
        LocalDateTime now = now();
        GuideDraft answer;
        List<String> changed;
        if (draft.isPresent()) {
            int nextRevision = Math.incrementExact(revision);
            if (!repository.restoreDraft(slug, revision, nextRevision, content, version, now, subject,
                                         caller.name())) {
                throw new IllegalStateException("A locked guide draft changed under its lock");
            }
            changed = content.fieldsChangedFrom(draft.get().content(), false);
            answer = new GuideDraft(slug, nextRevision, content, version, now, caller.name());
        } else {
            repository.insertDraft(slug, content, version, now, subject, caller.name());
            changed = content.fieldsChangedFrom(publishedContent(slug, published), false);
            answer = new GuideDraft(slug, 0, content, version, now, caller.name());
        }
        record(caller, AuditAction.GUIDE_RESTORED, slug, changed);
        return answer;
    }

    /** A path's version number, at most nine digits; anything else names no version. */
    private static Optional<Integer> versionNumber(String text) {
        return text != null && text.matches("\\d{1,9}") ? Optional.of(Integer.parseInt(text)) : Optional.empty();
    }

    /** Microseconds, as the column holds them, so an answer built here reads back the same. */
    private static LocalDateTime now() {
        return AuditClock.now().truncatedTo(ChronoUnit.MICROS);
    }

    /** Locks the guide and answers its published version; 404 for a slug that is not one of the 20. */
    private int lockGuide(String slug) {
        return repository.lockGuide(slug).orElseThrow(() -> new NotFoundError(GuidanceService.NO_SUCH_GUIDE));
    }

    /**
     * The locked draft, when it is at {@code revision}: 404 when there is none, 409 when it has moved on.
     */
    private GuideDraft currentDraft(String slug, int revision) {
        GuideDraft draft = repository.findDraftForUpdate(slug).orElseThrow(() -> new NotFoundError(NO_DRAFT));
        if (draft.revision() != revision) {
            throw new ConflictError(STALE);
        }
        return draft;
    }

    private GuideContent publishedContent(String slug, int version) {
        return repository.findVersion(slug, version)
            .orElseThrow(() -> new IllegalStateException("A guide's published version is missing"))
            .content();
    }

    private void record(CurrentUser caller, AuditAction action, String slug, List<String> fields) {
        audit.record(AuditEntry.of(action, AuditActor.of(caller), AuditEntities.GUIDE, slug, null)
                         .withFields(fields),
                     List.of());
    }

    /**
     * A body's whole number of 0 or more; anything else, a string included, is 400 on {@code revision}.
     */
    static int revision(Object value) {
        if (value instanceof Integer revision && revision >= 0) {
            return revision;
        }
        throw invalid(REVISION, RELOAD);
    }

    /** A query parameter's digits, at most nine of them; anything else, absence included, is 400 on it. */
    static int revisionParameter(String text) {
        if (text != null && text.matches("\\d{1,9}")) {
            return Integer.parseInt(text);
        }
        throw invalid(REVISION, RELOAD);
    }

    private static InvalidInputError invalid(String field, String message) {
        return new InvalidInputError(message, List.of(new FieldError(field, message)));
    }
}
