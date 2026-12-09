package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The default gate, chosen when there is no stand-in and no GOV.UK Pay key ({@link PaymentGateChoice}): every submit
 * is refused with {@link PaymentGateUnavailableException}. It is a hard gate, never a permissive default.
 *
 * <p>{@link Primary} states what the conditions already guarantee: exactly one of the three gates exists in any
 * context, and if two ever did, this fail-closed one would win.
 */
@Component
@Primary
@Conditional(PaymentGateChoice.NotOnboardedChosen.class)
public class NotOnboardedPaymentGate implements PaymentGate {

    @Override
    public VerifiedPayment verify(String citizenUid, UUID draftId) {
        throw new PaymentGateUnavailableException();
    }
}
