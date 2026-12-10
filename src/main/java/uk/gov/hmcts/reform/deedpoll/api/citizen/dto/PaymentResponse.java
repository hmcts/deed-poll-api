package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenPaymentService.PaymentView;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenPaymentState;

/**
 * A draft's payment, for deed-poll-web: where the citizen pays, and what GOV.UK Pay last said. Never the payment's
 * id, its reference or anything of the application. {@link #toString()} never prints {@code nextUrl}, which is as good
 * as a session for the payment.
 *
 * @param state       GOV.UK Pay's status, or {@code not_started}
 * @param amountPence the fee frozen onto the payment, in pence; null when there is no payment
 * @param nextUrl     the GOV.UK Pay page to send the citizen to; null once the payment can no longer be paid
 */
public record PaymentResponse(
    @Schema(description = "GOV.UK Pay's state.status for the draft's payment, or not_started. Only success means the "
        + "money was taken; submit checks with GOV.UK Pay again.", requiredMode = Schema.RequiredMode.REQUIRED)
    CitizenPaymentState state,
    @Schema(description = "The fee frozen onto the payment when it was started, in pence; null with no payment.",
        nullable = true)
    Integer amountPence,
    @Schema(description = "The GOV.UK Pay page to send the citizen to, only while the payment can still be paid. "
        + "Never log or store it.", nullable = true)
    String nextUrl) {

    public static PaymentResponse from(PaymentView view) {
        return new PaymentResponse(view.state(), view.amountPence(), view.nextUrl());
    }

    @Override
    public String toString() {
        return "PaymentResponse[state=" + state + ", amountPence=" + amountPence + "]";
    }
}
