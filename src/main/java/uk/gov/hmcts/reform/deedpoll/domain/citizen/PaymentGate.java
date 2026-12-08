package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import java.util.UUID;

/**
 * The only thing that decides whether a citizen's submit may proceed (plan 20261207, decisions 2 and 12). A request
 * body, header or query value is never evidence of payment: the gate is asked about a citizen and a draft and finds
 * the payment itself.
 *
 * <p><b>Contract for a real implementation.</b> {@link #verify} returns only when the payment found for this citizen
 * and this draft:
 * <ul>
 *   <li>has a successful status,</li>
 *   <li>is for exactly the fee the api expects,</li>
 *   <li>is in GBP, and</li>
 *   <li>is bound to this citizen and this draft (not merely to a reference someone presents).</li>
 * </ul>
 * Otherwise it throws {@link PaymentRefusedException}; when it cannot answer at all it throws
 * {@link PaymentGateUnavailableException}. It never logs a uid, and logs a reference only as
 * {@link VerifiedPayment#lastFour()}.
 *
 * <p>{@link PaymentGateChoice} decides which one exists: {@link StandInPaymentGate} only while
 * {@code deedpoll.citizen.payment.stand-in=true}, which the chart sets in AAT and preview and never elsewhere; else
 * {@link GovUkPayPaymentGate} when a GOV.UK Pay key is configured; else {@link NotOnboardedPaymentGate}, which fails
 * closed.
 */
public interface PaymentGate {

    VerifiedPayment verify(String citizenUid, UUID draftId);
}
