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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.ApplicationResponse;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.ApplicationSummaryResponse;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.CreateApplicationRequest;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.SaveApplicationRequest;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.SubmitApplicationResponse;
import uk.gov.hmcts.reform.deedpoll.auth.CitizenCallers;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftService;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenSubmitService;
import org.springframework.http.ResponseEntity;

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
    private final CitizenSubmitService submits;

    public CitizenApplicationController(CitizenDraftService drafts, CitizenSubmitService submits) {
        this.drafts = drafts;
        this.submits = submits;
    }

    @Operation(operationId = "createCitizenApplication", summary = "Start a draft application with its first page",
        description = "At most 3 open drafts per citizen: a fourth is 409 TOO_MANY_DRAFTS. Submitted applications "
            + "do not count.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "The draft was started.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
            description = "The first page's answers are not valid.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
            description = "TOO_MANY_DRAFTS: the citizen already has 3 open drafts. Submit or delete one first.",
            content = @io.swagger.v3.oas.annotations.media.Content(
                schema = @io.swagger.v3.oas.annotations.media.Schema(
                    implementation = uk.gov.hmcts.reform.deedpoll.api.citizen.dto.DraftError.class)))
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApplicationResponse create(@RequestBody CreateApplicationRequest request) {
        return ApplicationResponse.from(drafts.create(CitizenCallers.required(), request.answers(),
            request.progress(), request.citizenship()));
    }

    /**
     * The one value {@code include} takes.
     */
    static final String INCLUDE_SUBMITTED = "submitted";

    @Operation(operationId = "listCitizenApplications", summary = "The caller's applications, newest first",
        description = "Without include: the caller's unsubmitted, unexpired drafts (a new one is refused once 3 "
            + "are open), exactly as before the dashboard. With include=submitted: those drafts and the caller's "
            + "submitted applications (at most 100, newest first), each with a citizen status. An application "
            + "being deleted, or deleted, is not listed. Ordered by updated_at, or submitted_at for a submitted "
            + "application, newest first, then id. "
            + "Any other value of include is 400.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "The caller's applications, newest first.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
            description = "include is present and is not submitted.")
    @GetMapping
    public List<ApplicationSummaryResponse> list(
            @io.swagger.v3.oas.annotations.Parameter(description = "submitted to add the caller's submitted "
                + "applications; absent for drafts only.",
                schema = @io.swagger.v3.oas.annotations.media.Schema(type = "string",
                    allowableValues = {INCLUDE_SUBMITTED}))
            @RequestParam(required = false) String include) {
        boolean includeSubmitted = includesSubmitted(include);
        return drafts.list(CitizenCallers.required(), includeSubmitted).stream()
            .map(ApplicationSummaryResponse::from).toList();
    }

    /**
     * Absent: drafts only, as before the dashboard. {@code submitted}: drafts and submitted. Anything else: 400.
     */
    static boolean includesSubmitted(String include) {
        if (include == null) {
            return false;
        }
        if (INCLUDE_SUBMITTED.equals(include)) {
            return true;
        }
        throw new InvalidInputError("Invalid list request",
            List.of(new FieldError("include", "include must be submitted, or absent")));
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

    @Operation(operationId = "deleteCitizenApplication", summary = "Delete one of the caller's drafts",
        description = "A draft that may hold money is never deleted. An unfinished payment is checked with GOV.UK Pay "
            + "first; if it was paid, or GOV.UK Pay cannot be asked, the answer is 409 HOLDS_PAYMENT and nothing "
            + "changes. Only a draft with no payment, or whose payment ended unpaid, is deleted.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "204", description = "The draft was deleted.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
            description = "Another citizen's, an expired, a submitted or an unknown draft.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
            description = "HOLDS_PAYMENT: the draft has a payment that was taken, may still be taken, or could not "
                + "be checked with GOV.UK Pay.",
            content = @io.swagger.v3.oas.annotations.media.Content(
                schema = @io.swagger.v3.oas.annotations.media.Schema(
                    implementation = uk.gov.hmcts.reform.deedpoll.api.citizen.dto.DraftError.class)))
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        drafts.delete(CitizenCallers.required(), parse(id));
    }

    @Operation(operationId = "submitCitizenApplication", summary = "Submit a paid draft as an application",
        description = "Only after a verified payment: the api finds the payment itself and nothing in the request "
            + "is evidence of one. Creates the case and queues the confirmation in one transaction and answers 201 "
            + "with the case's reference. Submitting a draft that was already submitted answers 200 with the same "
            + "reference and creates nothing. 400 names the journey fields that are missing or invalid, before any "
            + "payment is asked about. 402: no acceptable payment was found. 404: not the caller's draft, or "
            + "unknown. 409: STALE_REVISION (saved while submitting) or PAYMENT_ALREADY_USED. 503: online "
            + "applications are not open in this environment.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201",
            description = "The application became a case; the body carries its reference.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "The draft was already submitted; the same reference, nothing created.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400",
            description = "The application is incomplete or invalid; the errors name journey fields only.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "402",
            description = "No acceptable payment was found for this citizen and draft.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404",
            description = "Another citizen's, an expired or an unknown draft that was never submitted.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
            description = "STALE_REVISION or PAYMENT_ALREADY_USED.",
            content = @io.swagger.v3.oas.annotations.media.Content(
                schema = @io.swagger.v3.oas.annotations.media.Schema(
                    implementation = uk.gov.hmcts.reform.deedpoll.api.citizen.dto.DraftError.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503",
            description = "Online applications cannot be submitted in this environment yet.")
    @PostMapping("/{id}/submit")
    public ResponseEntity<SubmitApplicationResponse> submit(@PathVariable String id) {
        CitizenSubmitService.Submitted answer = submits.submit(CitizenCallers.required(), parse(id));
        return ResponseEntity.status(answer.created() ? HttpStatus.CREATED : HttpStatus.OK)
            .body(new SubmitApplicationResponse(answer.reference()));
    }

    /** An id that is not a UUID can name no draft: the same 404, not a 400 that says which ids exist. */
    static UUID parse(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException notAnId) {
            throw new NotFoundError(CitizenDraftService.NOT_FOUND);
        }
    }
}
