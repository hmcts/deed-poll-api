package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.reform.deedpoll.api.ApiError;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.PaymentResponse;
import uk.gov.hmcts.reform.deedpoll.auth.CitizenCallers;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenPaymentService;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenPaymentService.PaymentView;

/**
 * A citizen's GOV.UK Pay payment for one of their drafts (plan 20261208). Nothing in a request chooses the amount,
 * the reference or where GOV.UK Pay sends the citizen back to. Every answer is {@code no-store}, because it may carry
 * the page the citizen pays on.
 */
@RestController
@RequestMapping("/citizen/applications/{id}/payment")
public class CitizenPaymentController {

    private final CitizenPaymentService payments;

    public CitizenPaymentController(CitizenPaymentService payments) {
        this.payments = payments;
    }

    @Operation(operationId = "startCitizenPayment", summary = "Start, or resume, the payment for a draft",
        description = "Takes no body. Creates a GOV.UK Pay payment for the fee the Delivery Manager has set, frozen "
            + "onto the payment, and answers 201 with nextUrl, the GOV.UK Pay page to send the citizen to. A draft "
            + "whose payment is still in progress answers 200 with that payment's nextUrl and creates nothing; a "
            + "paid one answers 200 with state success and no nextUrl. Only a payment GOV.UK Pay reports failed, "
            + "cancelled or expired is replaced. GOV.UK Pay returns the citizen to deed-poll-web's return page for "
            + "the draft. 400: the draft would be refused at submit, so no payment is created; the errors name "
            + "journey fields only, as submit's 400 does. A draft already paid, or with a payment in progress, is "
            + "answered as above whatever its answers now say. 404: not the caller's draft, or unknown. 503: no fee "
            + "is set, payments are not configured "
            + "in this environment, GOV.UK Pay could not be reached, or another start for the draft is in flight.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "A payment was created; send the citizen to nextUrl."),
        @ApiResponse(responseCode = "200", description = "The draft's existing payment: in progress (with nextUrl "
            + "while it can still be paid) or already paid (state success); nothing created."),
        @ApiResponse(responseCode = "400", description = "The application is incomplete or invalid, so no payment "
            + "was created; the errors name journey fields only.",
            content = @Content(schema = @Schema(implementation = ApiError.class))),
        @ApiResponse(responseCode = "404", description = "Another citizen's, an expired, a submitted or an unknown "
            + "draft.", content = @Content(schema = @Schema(implementation = ApiError.class))),
        @ApiResponse(responseCode = "503", description = "Payments cannot be taken now; nothing was charged.",
            content = @Content(schema = @Schema(implementation = ApiError.class)))})
    @PostMapping
    public ResponseEntity<PaymentResponse> start(@PathVariable String id) {
        PaymentView view = payments.start(CitizenCallers.required(), CitizenApplicationController.parse(id));
        return answer(view.created() ? HttpStatus.CREATED : HttpStatus.OK, view);
    }

    @Operation(operationId = "getCitizenPayment", summary = "The state of a draft's payment",
        description = "For deed-poll-web's return page: asks GOV.UK Pay now and answers its state, with nextUrl "
            + "while the payment can still be paid. A draft with no payment is state not_started. This is not "
            + "evidence of payment: submit asks GOV.UK Pay itself. 404: not the caller's draft, or unknown. 503: "
            + "payments are not configured in this environment, or GOV.UK Pay could not be reached.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "The payment's state as GOV.UK Pay reports it."),
        @ApiResponse(responseCode = "404", description = "Another citizen's, an expired, a submitted or an unknown "
            + "draft.", content = @Content(schema = @Schema(implementation = ApiError.class))),
        @ApiResponse(responseCode = "503", description = "The payment cannot be read now.",
            content = @Content(schema = @Schema(implementation = ApiError.class)))})
    @GetMapping
    public ResponseEntity<PaymentResponse> status(@PathVariable String id) {
        return answer(HttpStatus.OK, payments.status(CitizenCallers.required(),
            CitizenApplicationController.parse(id)));
    }

    private static ResponseEntity<PaymentResponse> answer(HttpStatus status, PaymentView view) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(PaymentResponse.from(view));
    }
}
