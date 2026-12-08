package uk.gov.hmcts.reform.deedpoll.api.caseworker.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.reform.deedpoll.api.AuditedAs;
import uk.gov.hmcts.reform.deedpoll.api.GazetteError;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GazetteMembersResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GazettePreviewResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GazetteRequestsResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GazetteResendRecipientResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GazetteResendResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GazetteResendsResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.GazetteStatusResponse;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.PreviewGazetteRequest;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.ResendGazetteRequest;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.SubmitGazetteRequest;
import uk.gov.hmcts.reform.deedpoll.auth.CurrentUsers;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Capability;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteBodies;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteDelivery;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazettePreviews;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteResendDelivery;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteResendStatuses;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteRequestState;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteStatuses;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/caseworker")
public class CaseworkerGazetteRequestsController {
    private final GazettePreviews previews;
    private final GazetteDelivery delivery;
    private final GazetteStatuses statuses;
    private final GazetteResendDelivery resendDelivery;
    private final GazetteResendStatuses resendStatuses;

    public CaseworkerGazetteRequestsController(GazettePreviews previews, GazetteDelivery delivery,
                                               GazetteStatuses statuses, GazetteResendDelivery resendDelivery,
                                               GazetteResendStatuses resendStatuses) {
        this.resendDelivery = resendDelivery;
        this.resendStatuses = resendStatuses;
        this.previews = previews;
        this.delivery = delivery;
        this.statuses = statuses;
    }

    @Operation(operationId = "previewGazetteNotice", summary = "Check Gazette selection for confirmation",
        description = "Requires caseworker-deedpoll-team-leader or caseworker-deedpoll-delivery-manager "
            + "(ACCESS_GAZETTE). "
            + "Checks recipient, readiness, reservations "
            + "and configuration. "
            + "Returns a 30-minute comparison token. No reservations, uploads or notes are written.")
    @ApiResponse(responseCode = "200",
        content = @Content(schema = @Schema(implementation = GazettePreviewResponse.class)))
    @ApiResponse(responseCode = "409", content = @Content(schema = @Schema(implementation = GazetteError.class)))
    @ApiResponse(responseCode = "503", content = @Content(schema = @Schema(implementation = GazetteError.class)))
    @PostMapping("/gazette-notice-previews")
    public GazettePreviewResponse preview(@RequestBody PreviewGazetteRequest body) {
        CurrentUser caller = gazetteCaller();
        return GazettePreviewResponse.from(previews.preview(caller, GazetteBodies.selection(body.fields(), false)));
    }

    @Operation(operationId = "submitGazetteNotice", summary = "Submit or resolve a Gazette request",
        description = "Requires caseworker-deedpoll-team-leader or caseworker-deedpoll-delivery-manager "
            + "(ACCESS_GAZETTE). "
            + "Sending is disabled by default. "
            + "When configured and enabled, "
            + "a fresh confirmed request makes at most one email attempt. Repeats resolve recorded status only. "
            + "202 means Preparing/Sending; 200 means terminal, not necessarily sent. "
            + "Reuse the original key and body after a lost response. Never retry an uncertain request with a new key.")
    @ApiResponse(responseCode = "200",
        content = @Content(schema = @Schema(implementation = GazetteStatusResponse.class)))
    @ApiResponse(responseCode = "202",
        content = @Content(schema = @Schema(implementation = GazetteStatusResponse.class)))
    @ApiResponse(responseCode = "409", content = @Content(schema = @Schema(implementation = GazetteError.class)))
    @ApiResponse(responseCode = "503", content = @Content(schema = @Schema(implementation = GazetteError.class)))
    @AuditedAs(AuditAction.GAZETTE_NOTICE_SENT)
    @PostMapping("/gazette-notices")
    public ResponseEntity<GazetteStatusResponse> submit(@RequestBody SubmitGazetteRequest body,
                                                       @RequestHeader("Idempotency-Key") String header) {
        CurrentUser caller = gazetteCaller();
        UUID key = key(header);
        List<String> ids = GazetteBodies.selection(body.fields(), true);
        String token = GazetteBodies.fingerprint(body.fields());
        int revision = GazetteBodies.revision(body.fields());
        UUID batch = delivery.submit(caller, key, ids, token, revision);
        GazetteStatusResponse status = GazetteStatusResponse.from(statuses.detail(caller, batch));
        boolean pending = status.state() == GazetteRequestState.Preparing
            || status.state() == GazetteRequestState.Sending;
        return ResponseEntity.status(pending ? 202 : 200)
            .location(URI.create("/caseworker/gazette-notices/" + batch)).body(status);
    }

    @Operation(operationId = "getGazetteRequests", summary = "Read Gazette request statuses",
        description = "Requires caseworker-deedpoll-team-leader or caseworker-deedpoll-delivery-manager "
            + "(ACCESS_GAZETTE). "
            + "Newest submission first, then descending batch ID. "
            + "Legacy sent batches remain in sent history. Page defaults to 1; size defaults to 25, capped at 100.")
    @GetMapping("/gazette-notice-requests")
    public GazetteRequestsResponse requests(@RequestParam(required = false) String page,
                                            @RequestParam(required = false) String size,
                                            @RequestParam(required = false) String state) {
        return GazetteRequestsResponse.from(statuses.list(CurrentUsers.required(), page, size, state));
    }

    @Operation(operationId = "getGazetteNotice", summary = "Read one Gazette batch status",
        description = "Requires caseworker-deedpoll-team-leader or caseworker-deedpoll-delivery-manager "
            + "(ACCESS_GAZETTE). "
            + "Includes legacy sent batches, with unknown submission, "
            + "recipient and group facts null. Sent means accepted by Notify, not delivered or published.")
    @GetMapping("/gazette-notices/{batchId}")
    public GazetteStatusResponse detail(@PathVariable UUID batchId) {
        return GazetteStatusResponse.from(statuses.detail(CurrentUsers.required(), batchId));
    }

    @Operation(operationId = "getGazetteNoticeCases", summary = "Read all frozen Gazette batch references",
        description = "Requires caseworker-deedpoll-team-leader or caseworker-deedpoll-delivery-manager "
            + "(ACCESS_GAZETTE). "
            + "Reference then case ID ordering, independent of live cases. "
            + "Page defaults to 1; size defaults to 25, capped at 100. Includes legacy batches.")
    @GetMapping("/gazette-notices/{batchId}/cases")
    public GazetteMembersResponse members(@PathVariable UUID batchId, @RequestParam(required = false) String page,
                                          @RequestParam(required = false) String size) {
        return GazetteMembersResponse.from(statuses.members(CurrentUsers.required(), batchId, page, size));
    }

    @Operation(operationId = "resendGazetteNotice", summary = "Resend a sent Gazette batch",
        description = "Requires caseworker-deedpoll-team-leader or caseworker-deedpoll-delivery-manager "
            + "(ACCESS_GAZETTE). "
            + "Emails the saved recipient fresh download links to the batch's stored files, while they are held. "
            + "Refused with 409 BATCH_NOT_SENT, FILES_UNAVAILABLE, RESEND_IN_PROGRESS, RECIPIENT_CHANGED or "
            + "REQUEST_KEY_REUSED. A resend never changes the batch, its reservations or any case date. "
            + "202 means Preparing/Sending; 200 means terminal or a repeat. An uncertain resend is never retried "
            + "automatically; never retry it with a new key.")
    @ApiResponse(responseCode = "200",
        content = @Content(schema = @Schema(implementation = GazetteResendResponse.class)))
    @ApiResponse(responseCode = "202",
        content = @Content(schema = @Schema(implementation = GazetteResendResponse.class)))
    @ApiResponse(responseCode = "409", content = @Content(schema = @Schema(implementation = GazetteError.class)))
    @ApiResponse(responseCode = "503", content = @Content(schema = @Schema(implementation = GazetteError.class)))
    @AuditedAs(AuditAction.GAZETTE_NOTICE_RESENT)
    @PostMapping("/gazette-notices/{batchId}/resends")
    public ResponseEntity<GazetteResendResponse> resend(@PathVariable UUID batchId,
                                                       @RequestBody ResendGazetteRequest body,
                                                       @RequestHeader("Idempotency-Key") String header) {
        CurrentUser caller = gazetteCaller();
        UUID key = key(header);
        if (body == null || body.recipientRevision() == null || body.recipientRevision() < 0) {
            throw new InvalidInputError("recipientRevision must be a non-negative integer.");
        }
        UUID resend = resendDelivery.submit(caller, batchId, key, body.recipientRevision());
        GazetteResendResponse status = GazetteResendResponse.from(resendStatuses.one(caller, batchId, resend));
        boolean pending = status.state() == GazetteRequestState.Preparing
            || status.state() == GazetteRequestState.Sending;
        return ResponseEntity.status(pending ? 202 : 200).location(URI.create(
            "/caseworker/gazette-notices/" + batchId + "/resends/" + resend)).body(status);
    }

    @Operation(operationId = "getGazetteNoticeResends", summary = "Read a Gazette batch's resends",
        description = "Requires caseworker-deedpoll-team-leader or caseworker-deedpoll-delivery-manager "
            + "(ACCESS_GAZETTE). Newest first.")
    @GetMapping("/gazette-notices/{batchId}/resends")
    public GazetteResendsResponse resends(@PathVariable UUID batchId) {
        return GazetteResendsResponse.from(resendStatuses.list(CurrentUsers.required(), batchId));
    }

    @Operation(operationId = "getGazetteNoticeResend", summary = "Read one Gazette resend's status",
        description = "Requires caseworker-deedpoll-team-leader or caseworker-deedpoll-delivery-manager "
            + "(ACCESS_GAZETTE). Sent means accepted by Notify, not delivered.")
    @GetMapping("/gazette-notices/{batchId}/resends/{resendId}")
    public GazetteResendResponse resendDetail(@PathVariable UUID batchId, @PathVariable UUID resendId) {
        return GazetteResendResponse.from(resendStatuses.one(CurrentUsers.required(), batchId, resendId));
    }

    @Operation(operationId = "getGazetteResendRecipient", summary = "Read the recipient a Gazette resend goes to",
        description = "Requires caseworker-deedpoll-team-leader or caseworker-deedpoll-delivery-manager "
            + "(ACCESS_GAZETTE). Returns the address a resend goes to and the revision to send back as "
            + "`recipientRevision`. recipientEmail is null when no recipient is saved. Reads only; "
            + "it does not depend on the batch's state.")
    @GetMapping("/gazette-notices/{batchId}/resend-recipient")
    public GazetteResendRecipientResponse resendRecipient(@PathVariable UUID batchId) {
        return GazetteResendRecipientResponse.from(resendStatuses.recipient(CurrentUsers.required(), batchId));
    }

    private static CurrentUser gazetteCaller() {
        CurrentUser caller = CurrentUsers.required();
        caller.require(Capability.ACCESS_GAZETTE);
        return caller;
    }

    private static UUID key(String header) {
        try {
            UUID key = UUID.fromString(header);
            if (!key.toString().equalsIgnoreCase(header)) {
                throw new IllegalArgumentException("Non-canonical UUID");
            }
            return key;
        } catch (IllegalArgumentException invalid) {
            throw new InvalidInputError("Idempotency-Key must be a UUID.");
        }
    }
}
