package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The default gate: GOV.UK Pay is not onboarded, so every submit is refused with
 * {@link PaymentGateUnavailableException} until a real gate
 * replaces this one. It is a hard gate, never a permissive default.
 */
@Component
@ConditionalOnProperty(name = "deedpoll.citizen.payment.stand-in", havingValue = "false", matchIfMissing = true)
public class NotOnboardedPaymentGate implements PaymentGate {

    @Override
    public VerifiedPayment verify(String citizenUid, UUID draftId) {
        throw new PaymentGateUnavailableException();
    }
}
