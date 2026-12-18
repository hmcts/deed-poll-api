package uk.gov.hmcts.reform.deedpoll.api.caseworker.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.reform.deedpoll.api.AuditedAs;
import uk.gov.hmcts.reform.deedpoll.api.BoundedJsonBodies;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GuideDraftResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GuideLibraryResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GuideListResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GuideResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GuideVersionListResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GuideVersionResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.PublishGuideDraftRequest;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.RestoreGuideVersionRequest;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.SaveGuideDraftRequest;
import uk.gov.hmcts.reform.deedpoll.auth.CurrentUsers;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Capability;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuidanceService;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideEditing;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideReaders;

import jakarta.servlet.http.HttpServletRequest;

import java.util.Map;

/**
 * The staff guidance as staff read it (plan 20261218-guidance-editing, decision 3): the published version of each of
 * the 20 guides, never a draft. The judicial area has the same two reads for Masters.
 *
 * <p>And as Team leaders and Delivery Managers edit it (decision 5): the library, and each guide's one draft started,
 * saved, discarded and published, and its versions read and restored as the draft, all under
 * {@code EDIT_GUIDANCE}, checked before the body is read. {@code library}
 * is a literal path, so it never resolves as a slug.
 *
 * <p>The save, publish and restore bodies are not bound with {@code @RequestBody}: Spring would read and deserialise
 * one before the method is entered, so unparseable JSON or another media type would answer 400 or 415 to a caller
 * who is owed 403, and a caller without the capability could make the pod buffer a body of any size. As the
 * application deletion request does, the capability is checked first and the body is then read here, at most
 * {@link #MAX_BODY_BYTES} of it (413 beyond), and only as {@code application/json} (415 otherwise).
 */
@RestController
@RequestMapping("/caseworker/guidance")
public class CaseworkerGuidanceController {

    private static final String EDITORS = "Requires caseworker-deedpoll-team-leader or "
        + "caseworker-deedpoll-delivery-manager (EDIT_GUIDANCE), checked before the body is read. ";
    private static final String CLASH = " A revision other than the draft's is 409 (\"This draft has changed since "
        + "you opened it. Reload the guide before saving.\"), checked before anything else about the body; no draft "
        + "is 404, and so is an unknown slug.";

    /** The most of a save, publish or restore body ever read: far above any guide within the content limits. */
    static final int MAX_BODY_BYTES = 1024 * 1024;

    private final GuidanceService service;
    private final GuideEditing editing;
    private final ObjectMapper json;

    public CaseworkerGuidanceController(GuidanceService service, GuideEditing editing, ObjectMapper json) {
        this.service = service;
        this.editing = editing;
        this.json = json;
    }

    @Operation(operationId = "getGuidanceLibrary", summary = "Every guide with its published version and its draft",
        description = EDITORS + "Every guide, ordered by slug: its published version whole, and its draft (content, "
            + "revision, restoredFrom, updatedAt and updatedByName) or null. Admin searches and groups it; api does "
            + "not. Names only, never a subject.")
    @GetMapping("/library")
    public GuideLibraryResponse library() {
        return GuideLibraryResponse.from(editing.library(CurrentUsers.required()));
    }

    @Operation(operationId = "startGuideDraft", summary = "Start a draft of a guide",
        description = EDITORS + "The draft is a copy of the published version, block ids included, at revision 0. "
            + "A guide has at most one draft: 409 when it has one already. An unknown slug is 404.")
    @AuditedAs(AuditAction.GUIDE_DRAFT_STARTED)
    @PostMapping("/{slug}/draft")
    @ResponseStatus(HttpStatus.CREATED)
    public GuideDraftResponse startDraft(@PathVariable("slug") String slug) {
        return GuideDraftResponse.from(editing.start(CurrentUsers.required(), slug));
    }

    @Operation(operationId = "saveGuideDraft", summary = "Save a guide's draft, whole",
        description = EDITORS + "The body replaces the draft's title, summary and blocks. A block carrying an id "
            + "keeps it, and its availability, wherever it moves; the id must be one of the draft's, once. A block "
            + "with no id is new. availability is never accepted. Refusals are 400, one per offending field, on its "
            + "path (blocks[3].text). Saving what the draft already says changes nothing: the same revision, and "
            + "nothing audited." + CLASH,
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = SaveGuideDraftRequest.class))))
    @AuditedAs(AuditAction.GUIDE_DRAFT_CHANGED)
    @PutMapping("/{slug}/draft")
    public GuideDraftResponse saveDraft(@PathVariable("slug") String slug, HttpServletRequest http)
        throws HttpMediaTypeNotSupportedException {
        CurrentUser caller = editor();
        SaveGuideDraftRequest body = BoundedJsonBodies.read(http, json, SaveGuideDraftRequest.class, MAX_BODY_BYTES);
        return GuideDraftResponse.from(editing.save(caller, slug, body == null ? Map.of() : body.fields()));
    }

    @Operation(operationId = "discardGuideDraft", summary = "Discard a guide's draft",
        description = EDITORS + "revision is the draft's, as a query parameter; missing or not a whole number is "
            + "400. The published version is untouched." + CLASH)
    @AuditedAs(AuditAction.GUIDE_DRAFT_DISCARDED)
    @DeleteMapping("/{slug}/draft")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void discardDraft(@PathVariable("slug") String slug,
                             @RequestParam(name = "revision", required = false) String revision) {
        editing.discard(CurrentUsers.required(), slug, revision);
    }

    @Operation(operationId = "publishGuideDraft", summary = "Publish a guide's draft as its next version",
        description = EDITORS + "The draft becomes the next version, which readers then see, and is deleted. A "
            + "draft that says what the published version says (blocks compared without ids) is 400: \"The draft is "
            + "the same as the published guide.\" Answers the new published version." + CLASH,
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = PublishGuideDraftRequest.class))))
    @AuditedAs(AuditAction.GUIDE_PUBLISHED)
    @PostMapping("/{slug}/draft/publish")
    public GuideResponse publishDraft(@PathVariable("slug") String slug, HttpServletRequest http)
        throws HttpMediaTypeNotSupportedException {
        CurrentUser caller = editor();
        PublishGuideDraftRequest body =
            BoundedJsonBodies.read(http, json, PublishGuideDraftRequest.class, MAX_BODY_BYTES);
        return GuideResponse.from(editing.publish(caller, slug, body == null ? Map.of() : body.fields()));
    }

    @Operation(operationId = "listGuideVersions", summary = "A guide's versions, newest first",
        description = EDITORS + "Each version's number, publishedAt, publishedByName and restoredFrom, newest first. "
            + "Version 1 is the original guidance, with publishedAt and publishedByName null. Names only, never a "
            + "subject. An unknown slug is 404.")
    @GetMapping("/{slug}/versions")
    public GuideVersionListResponse versions(@PathVariable("slug") String slug) {
        return GuideVersionListResponse.from(editing.versions(CurrentUsers.required(), slug));
    }

    @Operation(operationId = "getGuideVersion", summary = "Read one version of a guide, whole",
        description = EDITORS + "The version's content, block ids included, and who published it by name. An "
            + "unknown slug, or a version the guide does not have, is 404.")
    @GetMapping("/{slug}/versions/{version}")
    public GuideVersionResponse version(@PathVariable("slug") String slug, @PathVariable("version") String version) {
        return GuideVersionResponse.from(editing.version(CurrentUsers.required(), slug, version));
    }

    @Operation(operationId = "restoreGuideVersion", summary = "Restore a version of a guide as its draft",
        description = EDITORS + "The draft becomes a copy of the version, block ids included, and remembers it as "
            + "restoredFrom, which is published with the next version. The body is revision alone: the draft's, or "
            + "null when the guide has no draft, which starts one. Any other revision is 409 (\"This draft has "
            + "changed since you opened it. Reload the guide before saving.\"). Restoring the published version is "
            + "allowed and discards the draft's changes. Nothing is published: readers see no change. An unknown "
            + "slug or version is 404. Answers the draft.",
        requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @Content(
            mediaType = "application/json", schema = @Schema(implementation = RestoreGuideVersionRequest.class))))
    @AuditedAs(AuditAction.GUIDE_RESTORED)
    @PostMapping("/{slug}/versions/{version}/restore")
    public GuideDraftResponse restore(@PathVariable("slug") String slug, @PathVariable("version") String version,
                                      HttpServletRequest http) throws HttpMediaTypeNotSupportedException {
        CurrentUser caller = editor();
        RestoreGuideVersionRequest body =
            BoundedJsonBodies.read(http, json, RestoreGuideVersionRequest.class, MAX_BODY_BYTES);
        return GuideDraftResponse.from(editing.restore(caller, slug, version, body == null ? Map.of() : body.fields()));
    }

    private static CurrentUser editor() {
        CurrentUser caller = CurrentUsers.required();
        caller.require(Capability.EDIT_GUIDANCE);
        return caller;
    }

    @Operation(operationId = "listGuides", summary = "List the published guides",
        description = "Any deed poll staff role. Every guide's published slug, title, summary, version and "
            + "publishedAt, ordered by slug; publishedAt is null for version 1, the original guidance. A draft is "
            + "never shown here. Which guide a person may read, and where it is linked, is admin's rule.")
    @GetMapping
    public GuideListResponse list() {
        return GuideListResponse.from(service.listPublished(CurrentUsers.required(), GuideReaders.STAFF));
    }

    @Operation(operationId = "getGuide", summary = "Read one published guide",
        description = "Any deed poll staff role. The guide's published version with its blocks, never a draft. "
            + "Blocks marked availability aat-only are included; admin decides where to show them. An unknown slug "
            + "is 404.")
    @GetMapping("/{slug}")
    public GuideResponse read(@PathVariable("slug") String slug) {
        return GuideResponse.from(service.published(CurrentUsers.required(), GuideReaders.STAFF, slug));
    }
}
