package uk.gov.hmcts.reform.deedpoll.api.caseworker.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.reform.deedpoll.api.ApiError;
import uk.gov.hmcts.reform.deedpoll.api.AuditedAs;
import uk.gov.hmcts.reform.deedpoll.api.CitizenEvidenceError;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.CitizenEvidenceResponse;
import uk.gov.hmcts.reform.deedpoll.auth.CurrentUsers;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenEvidenceRepairs;

/**
 * The staff retry of a citizen's evidence that needs attention (plan 20261214-citizen-5a, decision 8). {@code
 * REPAIR_CCD} is enforced in {@code CitizenEvidenceRepairs}; like the CCD attempts, this is the service's own plumbing,
 * so it sits beside the cases rather than under one. Admin's screen for it is later work; only the operation is
 * published. No body: the move is the whole request.
 */
@RestController
@RequestMapping("/caseworker/citizen-evidence")
public class CaseworkerCitizenEvidenceController {

    private final CitizenEvidenceRepairs repairs;

    public CaseworkerCitizenEvidenceController(CitizenEvidenceRepairs repairs) {
        this.repairs = repairs;
    }

    @Operation(operationId = "retryCitizenEvidence", summary = "Retry attaching a citizen's file that needs attention",
        description = "Moves a NeedsAttention row back to Waiting, its attempts reset, only when its upload reached "
            + "the document store and only the attach is missing, it was never promoted, or it is attached and only "
            + "its read-back ran out of tries. The attachment job then sends the attach event alone, the file's first "
            + "upload, or reads the file back again; it never sends a file a third time. "
            + "Requires REPAIR_CCD.")
    @ApiResponse(responseCode = "200", description = "The row as it now stands: Waiting.")
    @ApiResponse(responseCode = "404", description = "No such row, or its case is being deleted.",
        content = @Content(schema = @Schema(implementation = ApiError.class)))
    @ApiResponse(responseCode = "409", description = "NOT_NEEDING_ATTENTION (it is queued, being attached or attached: "
        + "reload) or NEEDS_INVESTIGATION (its upload may have reached the store, was refused, or stored different "
        + "bytes: see docs/CDAM-RECOVERY.md). Nothing is changed.",
        content = @Content(schema = @Schema(implementation = CitizenEvidenceError.class)))
    @AuditedAs(AuditAction.CITIZEN_EVIDENCE_RETRIED)
    @PostMapping("/{id}/retry")
    public CitizenEvidenceResponse retry(@PathVariable("id") String id) {
        return CitizenEvidenceResponse.from(repairs.retry(id, CurrentUsers.required()));
    }
}
