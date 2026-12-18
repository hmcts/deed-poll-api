package uk.gov.hmcts.reform.deedpoll.api.caseworker.controller;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GuideListResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GuideResponse;
import uk.gov.hmcts.reform.deedpoll.auth.CurrentUsers;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuidanceService;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideReaders;

/**
 * The staff guidance as staff read it (plan 20261218-guidance-editing, decision 3): the published version of each of
 * the 20 guides, never a draft. The judicial area has the same two reads for Masters.
 */
@RestController
@RequestMapping("/caseworker/guidance")
public class CaseworkerGuidanceController {

    private final GuidanceService service;

    public CaseworkerGuidanceController(GuidanceService service) {
        this.service = service;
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
