package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.util.Locale;

/**
 * Which {@link PaymentGate} is live (plan 20261208, decision 8), decided once, here, from configuration, and failing
 * closed:
 * <ol>
 *   <li>{@link #STAND_IN} only when {@code deedpoll.citizen.payment.stand-in} is exactly {@code true} (unchanged from
 *       plan 20261207; the chart sets it false everywhere);</li>
 *   <li>else {@link #GOVUK_PAY} when {@code deedpoll.govuk-pay.api-key} ({@code GOVUK_PAY_API_KEY}) is not blank;</li>
 *   <li>else {@link #NOT_ONBOARDED}, which refuses every submit.</li>
 * </ol>
 * Each gate is conditioned on its own member through the nested conditions, so exactly one exists in any context and
 * the three can never disagree about the rule.
 */
public enum PaymentGateChoice {
    STAND_IN, GOVUK_PAY, NOT_ONBOARDED;

    static final String STAND_IN_PROPERTY = "deedpoll.citizen.payment.stand-in";
    static final String API_KEY_PROPERTY = "deedpoll.govuk-pay.api-key";

    /** The rule itself: a stand-in switch and a key, nothing else. */
    public static PaymentGateChoice of(String standIn, String apiKey) {
        if (standIn != null && "true".equals(standIn.trim().toLowerCase(Locale.ROOT))) {
            return STAND_IN;
        }
        if (apiKey != null && !apiKey.isBlank()) {
            return GOVUK_PAY;
        }
        return NOT_ONBOARDED;
    }

    static PaymentGateChoice of(PropertyResolver properties) {
        return of(properties.getProperty(STAND_IN_PROPERTY), properties.getProperty(API_KEY_PROPERTY));
    }

    private abstract static class Chosen implements Condition {

        private final PaymentGateChoice choice;

        Chosen(PaymentGateChoice choice) {
            this.choice = choice;
        }

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return of(context.getEnvironment()) == choice;
        }
    }

    /**
     * Matches when {@link #STAND_IN} is the choice.
     */
    static final class StandInChosen extends Chosen {
        StandInChosen() {
            super(STAND_IN);
        }
    }

    /**
     * Matches when {@link #GOVUK_PAY} is the choice.
     */
    static final class GovUkPayChosen extends Chosen {
        GovUkPayChosen() {
            super(GOVUK_PAY);
        }
    }

    /**
     * Matches when {@link #NOT_ONBOARDED} is the choice.
     */
    static final class NotOnboardedChosen extends Chosen {
        NotOnboardedChosen() {
            super(NOT_ONBOARDED);
        }
    }
}
