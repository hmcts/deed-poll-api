package uk.gov.hmcts.reform.deedpoll.api.judicial.controller;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.reform.deedpoll.api.judicial.dto.JudicialGuide;
import uk.gov.hmcts.reform.deedpoll.api.judicial.dto.JudicialGuideList;
import uk.gov.hmcts.reform.deedpoll.auth.CurrentUsers;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuidanceService;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideReaders;

/**
 * The staff guidance as a Master reads it (plan 20261218-guidance-editing, decision 3): the caseworker area's two
 * reads, with this area's own DTOs. Masters read guidance and never edit it.
 */
@RestController
@RequestMapping("/judicial/guidance")
public class JudicialGuidanceController {

    private final GuidanceService service;

    public JudicialGuidanceController(GuidanceService service) {
        this.service = service;
    }

    @Operation(operationId = "listJudicialGuides", summary = "List the published guides",
        description = "Requires caseworker-deedpoll-judicial. Every guide's published slug, title, summary, version "
            + "and publishedAt, ordered by slug; publishedAt is null for version 1, the original guidance. A draft is "
            + "never shown here. Which guide a Master may read, and where it is linked, is admin's rule.")
    @GetMapping
    public JudicialGuideList list() {
        return JudicialGuideList.from(service.listPublished(CurrentUsers.required(), GuideReaders.JUDICIAL));
    }

    @Operation(operationId = "getJudicialGuide", summary = "Read one published guide",
        description = "Requires caseworker-deedpoll-judicial. The guide's published version with its blocks, never a "
            + "draft. Blocks marked availability aat-only are included; admin decides where to show them. An unknown "
            + "slug is 404.")
    @GetMapping("/{slug}")
    public JudicialGuide read(@PathVariable("slug") String slug) {
        return JudicialGuide.from(service.published(CurrentUsers.required(), GuideReaders.JUDICIAL, slug));
    }
}
