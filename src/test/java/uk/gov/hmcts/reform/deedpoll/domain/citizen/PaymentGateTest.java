package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Import;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayClient;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class PaymentGateTest {

    private static final Instant TAKEN = Instant.parse("2026-12-07T10:00:00Z");
    private static final UUID DRAFT = UUID.randomUUID();

    private final StandInPayments payments = new StandInPayments();
    private final StandInPaymentGate gate = new StandInPaymentGate(payments);

    private static StandInPayments.Recorded paid(String reference) {
        return new StandInPayments.Recorded(reference, true, StandInPaymentGate.STAND_IN_FEE_PENCE, "GBP", TAKEN);
    }

    private void refused(String uid, UUID draft, PaymentRefusedException.Reason reason) {
        assertThatThrownBy(() -> gate.verify(uid, draft))
            .isInstanceOfSatisfying(PaymentRefusedException.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }

    @Test
    void recordedSuccessfulPaymentIsVerifiedAndLabelledAStandIn() {
        payments.recordPayment("uid-1", DRAFT, paid("pay-ref-1234"));

        VerifiedPayment verified = gate.verify("uid-1", DRAFT);

        assertThat(verified.reference()).isEqualTo("pay-ref-1234");
        assertThat(verified.paymentId()).as("the stand-in has no GOV.UK Pay id: its recorded reference stands in")
            .isEqualTo("pay-ref-1234");
        assertThat(verified.amountPence()).isEqualTo(StandInPaymentGate.STAND_IN_FEE_PENCE);
        assertThat(verified.currency()).isEqualTo("GBP");
        assertThat(verified.takenAt()).isEqualTo(TAKEN);
        assertThat(verified.standIn()).isTrue();
    }

    @Test
    void noRecordedPaymentIsRefused() {
        refused("uid-1", DRAFT, PaymentRefusedException.Reason.NO_PAYMENT);
    }

    @Test
    void paymentRecordedForAnotherCitizenOrAnotherDraftIsNotThisOnes() {
        payments.recordPayment("uid-1", DRAFT, paid("pay-ref-1234"));

        refused("uid-2", DRAFT, PaymentRefusedException.Reason.NO_PAYMENT);
        refused("uid-1", UUID.randomUUID(), PaymentRefusedException.Reason.NO_PAYMENT);
    }

    @Test
    void anUnsuccessfulPaymentIsRefused() {
        payments.recordPayment("uid-1", DRAFT,
            new StandInPayments.Recorded("r-1", false, StandInPaymentGate.STAND_IN_FEE_PENCE, "GBP", TAKEN));
        refused("uid-1", DRAFT, PaymentRefusedException.Reason.NOT_SUCCESSFUL);
    }

    @Test
    void wrongAmountIsRefused() {
        payments.recordPayment("uid-1", DRAFT, new StandInPayments.Recorded("r-1", true, 1, "GBP", TAKEN));
        refused("uid-1", DRAFT, PaymentRefusedException.Reason.WRONG_AMOUNT);
    }

    @Test
    void wrongCurrencyIsRefused() {
        payments.recordPayment("uid-1", DRAFT, new StandInPayments.Recorded("r-1", true,
            StandInPaymentGate.STAND_IN_FEE_PENCE, "EUR", TAKEN));
        refused("uid-1", DRAFT, PaymentRefusedException.Reason.WRONG_CURRENCY);
    }

    @Test
    void theReferenceIsLoggedAsItsLastFourCharactersOnly() {
        VerifiedPayment verified = new VerifiedPayment("abcdef123456", "pay-id-9876543210", 1300, "GBP",
            TAKEN, true);

        assertThat(verified.lastFour()).isEqualTo("3456");
        assertThat(verified.toString()).doesNotContain("abcdef123456").contains("3456")
            .doesNotContain("pay-id-9876543210").doesNotContain("3210");
        assertThat(new VerifiedPayment("ab", "p", 1300, "GBP", TAKEN, true).lastFour()).isEqualTo("ab");
    }

    @Test
    void verifiedPaymentHasAPaymentId() {
        assertThatThrownBy(() -> new VerifiedPayment("r-1", " ", 1300, "GBP", TAKEN, true))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new VerifiedPayment("r-1", null, 1300, "GBP", TAKEN, true))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    void theNotOnboardedGateRefusesEverySubmit() {
        NotOnboardedPaymentGate gate = new NotOnboardedPaymentGate();

        assertThatThrownBy(() -> gate.verify("uid-1", DRAFT))
            .isInstanceOf(PaymentGateUnavailableException.class);
    }

    @Import({NotOnboardedPaymentGate.class, StandInPaymentGate.class, StandInPayments.class,
        GovUkPayPaymentGate.class})
    static class Beans {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withBean(CitizenPaymentRepository.class, () -> mock(CitizenPaymentRepository.class))
        .withBean(GovUkPayClient.class, () -> mock(GovUkPayClient.class))
        .withUserConfiguration(Beans.class);

    @ParameterizedTest(name = "stand-in {0}, key {1}: {2}")
    @CsvSource(nullValues = "null", value = {
        "null, null, NOT_ONBOARDED",
        "false, null, NOT_ONBOARDED",
        "false, '', NOT_ONBOARDED",
        "false, '   ', NOT_ONBOARDED",
        "null, api_test_key, GOVUK_PAY",
        "false, api_test_key, GOVUK_PAY",
        "yes, api_test_key, GOVUK_PAY",
        "1, null, NOT_ONBOARDED",
        "true, null, STAND_IN",
        "' TRUE ', null, STAND_IN",
        "true, api_test_key, STAND_IN",
    })
    void theChoiceIsFailClosed(String standIn, String key, PaymentGateChoice expected) {
        assertThat(PaymentGateChoice.of(standIn, key)).isEqualTo(expected);
    }

    @Test
    void keySelectsTheRealGate() {
        runner.withPropertyValues("deedpoll.govuk-pay.api-key=api_test_key").run(context -> {
            assertThat(context).hasSingleBean(PaymentGate.class);
            assertThat(context).hasSingleBean(GovUkPayPaymentGate.class);
            assertThat(context).doesNotHaveBean(StandInPayments.class);
        });
    }

    @Test
    void blankKeyNeverSelectsTheRealGate() {
        runner.withPropertyValues("deedpoll.govuk-pay.api-key=   ").run(context -> {
            assertThat(context).hasSingleBean(NotOnboardedPaymentGate.class);
            assertThat(context).doesNotHaveBean(GovUkPayPaymentGate.class);
        });
    }

    @Test
    void theStandInWinsOverAKeyOnlyWhereItIsExplicitlyOn() {
        runner.withPropertyValues("deedpoll.govuk-pay.api-key=api_test_key",
            "deedpoll.citizen.payment.stand-in=true").run(context -> {
                assertThat(context).hasSingleBean(PaymentGate.class);
                assertThat(context).hasSingleBean(StandInPaymentGate.class);
            });
    }

    @Test
    void noPropertyIsTheFailClosedGate() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(PaymentGate.class);
            assertThat(context).hasSingleBean(NotOnboardedPaymentGate.class);
            assertThat(context).doesNotHaveBean(StandInPayments.class);
        });
    }

    @Test
    void falseIsTheFailClosedGate() {
        runner.withPropertyValues("deedpoll.citizen.payment.stand-in=false").run(context -> {
            assertThat(context).hasSingleBean(NotOnboardedPaymentGate.class);
            assertThat(context).doesNotHaveBean(StandInPaymentGate.class);
        });
    }

    @Test
    void onlyAnExplicitTrueSelectsTheStandIn() {
        runner.withPropertyValues("deedpoll.citizen.payment.stand-in=true").run(context -> {
            assertThat(context).hasSingleBean(PaymentGate.class);
            assertThat(context).hasSingleBean(StandInPaymentGate.class);
            assertThat(context).doesNotHaveBean(NotOnboardedPaymentGate.class);
        });
    }
}
