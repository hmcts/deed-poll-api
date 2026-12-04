package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.ApplicationResponse;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.ApplicationSummaryResponse;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.CreateApplicationRequest;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.SaveApplicationRequest;
import uk.gov.hmcts.reform.deedpoll.auth.CitizenCallers;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftService;

import java.util.List;
import java.util.UUID;

/**
 * A citizen's draft applications. Every operation is for the caller's own {@code uid}; another citizen's draft, an
 * expired one and an unknown id are all the same 404.
 */
@RestController
@RequestMapping("/citizen/applications")
public class CitizenApplicationController {

    private final CitizenDraftService drafts;

    public CitizenApplicationController(CitizenDraftService drafts) {
        this.drafts = drafts;
    }

    @Operation(operationId = "createCitizenApplication", summary = "Start a draft application with its first page",
        description = "At most 10 drafts per citizen: an eleventh is 409 TOO_MANY_DRAFTS.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApplicationResponse create(@RequestBody CreateApplicationRequest request) {
        return ApplicationResponse.from(drafts.create(CitizenCallers.required(), request.answers(),
            request.progress(), request.citizenship()));
    }

    @Operation(operationId = "listCitizenApplications", summary = "The caller's drafts, newest first")
    @GetMapping
    public List<ApplicationSummaryResponse> list() {
        return drafts.list(CitizenCallers.required()).stream().map(ApplicationSummaryResponse::from).toList();
    }

    @Operation(operationId = "getCitizenApplication", summary = "One of the caller's drafts")
    @GetMapping("/{id}")
    public ApplicationResponse get(@PathVariable String id) {
        return ApplicationResponse.from(drafts.get(CitizenCallers.required(), parse(id)));
    }

    @Operation(operationId = "saveCitizenApplication", summary = "Save one page of a draft",
        description = "A null answer removes its field. A stale revision is 409 STALE_REVISION.")
    @PatchMapping("/{id}")
    public ApplicationResponse save(@PathVariable String id, @RequestBody SaveApplicationRequest request) {
        return ApplicationResponse.from(drafts.save(CitizenCallers.required(), parse(id), request.revision(),
            request.answers(), request.progress(), request.citizenship()));
    }

    @Operation(operationId = "deleteCitizenApplication", summary = "Delete one of the caller's drafts")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        drafts.delete(CitizenCallers.required(), parse(id));
    }

    /** An id that is not a UUID can name no draft: the same 404, not a 400 that says which ids exist. */
    private static UUID parse(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException notAnId) {
            throw new NotFoundError(CitizenDraftService.NOT_FOUND);
        }
    }
}
