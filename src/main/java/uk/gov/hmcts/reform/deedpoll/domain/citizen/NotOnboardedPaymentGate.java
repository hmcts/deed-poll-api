package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The default gate: GOV.UK Pay is not onboarded, so every submit is refused with
 * {@link PaymentGateUnavailableException} until a real gate
 * replaces this one. It is a hard gate, never a permissive default.
 *
 * <p>{@link Primary} states what the conditions already guarantee: it and {@link StandInPaymentGate} are never both
 * present, and if they ever were the fail-closed one wins.
 */
@Component
@Primary
@ConditionalOnProperty(name = "deedpoll.citizen.payment.stand-in", havingValue = "false", matchIfMissing = true)
public class NotOnboardedPaymentGate implements PaymentGate {

    @Override
    public VerifiedPayment verify(String citizenUid, UUID draftId) {
        throw new PaymentGateUnavailableException();
    }
}
