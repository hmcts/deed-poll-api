package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayClient;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayProperties;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository.PaymentRow;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The real gate against a GOV.UK Pay stub (decision 12: no test calls GOV.UK Pay). */
class GovUkPayPaymentGateTest {

    private static final WireMockServer PAY = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    private static final String UID = "gate-citizen";
    private static final UUID DRAFT = UUID.randomUUID();
    private static final String PAYMENT_ID = "hu20sqlact5260q2nanm0q8u93";
    private static final String REFERENCE = "DP-3f9c1a7e2b5d4c08aa11";
    private static final int FEE = 4200;
    private static final Instant NOW = Instant.parse("2026-12-08T12:00:00Z");
    private static final PaymentRow ROW = new PaymentRow(UUID.randomUUID(), REFERENCE, PAYMENT_ID, FEE, "created",
        NOW.minusSeconds(600));

    static {
        PAY.start();
    }

    private final CitizenPaymentRepository payments = mock(CitizenPaymentRepository.class);
    private GovUkPayPaymentGate gate;

    @AfterAll
    static void stop() {
        PAY.stop();
    }

    @BeforeEach
    void setUp() {
        PAY.resetAll();
        when(payments.latestCreated(DRAFT, UID)).thenReturn(Optional.of(ROW));
        gate = gate("api_test_not-a-real-key");
    }

    private GovUkPayPaymentGate gate(String key) {
        GovUkPayClient client = new GovUkPayClient(new GovUkPayProperties(PAY.baseUrl(), key, "",
            Duration.ofSeconds(1), Duration.ofSeconds(1)));
        return new GovUkPayPaymentGate(payments, client, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static String body(String id, long amount, String reference, String status, boolean finished) {
        return """
            {"amount": %d, "description": "Deed poll application fee", "reference": "%s", "language": "en",
             "state": {"status": "%s", "finished": %s}, "payment_id": "%s", "payment_provider": "sandbox",
             "created_date": "2026-12-08T10:15:30.123Z", "return_url": "https://web.example.net/return",
             "_links": {"self": {"href": "https://publicapi.payments.service.gov.uk/v1/payments/%s",
               "method": "GET"}}}
            """.formatted(amount, reference, status, finished, id, id);
    }

    private static void answer(String status, boolean finished) {
        answer(200, body(PAYMENT_ID, FEE, REFERENCE, status, finished));
    }

    private static void answer(int status, String body) {
        PAY.stubFor(get(urlPathEqualTo("/v1/payments/" + PAYMENT_ID)).willReturn(aResponse().withStatus(status)
            .withHeader("Content-Type", "application/json").withBody(body)));
    }

    private void refused(PaymentRefusedException.Reason reason) {
        assertThatThrownBy(() -> gate.verify(UID, DRAFT)).isInstanceOfSatisfying(PaymentRefusedException.class,
            e -> assertThat(e.reason()).isEqualTo(reason));
    }

    private void unavailable() {
        assertThatThrownBy(() -> gate.verify(UID, DRAFT)).isInstanceOf(PaymentGateUnavailableException.class)
            .satisfies(e -> assertThat(e.getMessage()).doesNotContain(PAYMENT_ID, REFERENCE, UID));
    }

    private static int reads() {
        return PAY.findAll(anyRequestedFor(anyUrl())).size();
    }

    @Test
    @DisplayName("a successful payment for the frozen amount, id and reference is verified, as GBP and not a stand-in")
    void success() {
        answer("success", true);

        VerifiedPayment verified = gate.verify(UID, DRAFT);

        assertThat(verified.reference()).isEqualTo(REFERENCE);
        assertThat(verified.paymentId()).as("GOV.UK Pay's own id, not the merchant reference").isEqualTo(PAYMENT_ID);
        assertThat(verified.amountPence()).isEqualTo(FEE);
        assertThat(verified.currency()).isEqualTo("GBP");
        assertThat(verified.takenAt()).isEqualTo(NOW);
        assertThat(verified.standIn()).isFalse();
        assertThat(reads()).isEqualTo(1);
        assertThat(PAY.findAll(anyRequestedFor(anyUrl())).get(0).getHeader("Authorization"))
            .isEqualTo("Bearer api_test_not-a-real-key");
        verify(payments).recordStatus(ROW.id(), "success");
    }

    @Test
    @DisplayName("the stored status is never evidence: a row last seen success is still asked about")
    void storedStatusIsNotEvidence() {
        when(payments.latestCreated(DRAFT, UID)).thenReturn(Optional.of(
            new PaymentRow(ROW.id(), REFERENCE, PAYMENT_ID, FEE, "success", ROW.createdAt())));
        answer("failed", true);

        refused(PaymentRefusedException.Reason.NOT_SUCCESSFUL);
    }

    @Test
    @DisplayName("no created payment for this citizen and draft is NO_PAYMENT, and GOV.UK Pay is not asked")
    void noPayment() {
        when(payments.latestCreated(DRAFT, UID)).thenReturn(Optional.empty());

        refused(PaymentRefusedException.Reason.NO_PAYMENT);
        assertThatThrownBy(() -> gate.verify("someone-else", DRAFT)).isInstanceOf(PaymentRefusedException.class);
        assertThat(reads()).isZero();
    }

    @ParameterizedTest(name = "{0} is still in progress, not a failure")
    @ValueSource(strings = {"created", "started", "submitted", "capturable"})
    void inProgress(String status) {
        answer(status, false);

        refused(PaymentRefusedException.Reason.IN_PROGRESS);
    }

    @ParameterizedTest(name = "{0} is not successful")
    @ValueSource(strings = {"failed", "cancelled", "error", "something-new"})
    void notSuccessful(String status) {
        answer(status, true);

        refused(PaymentRefusedException.Reason.NOT_SUCCESSFUL);
    }

    @Test
    @DisplayName("a status this service does not know, unfinished, is in progress and never success")
    void unknownUnfinished() {
        answer("something-new", false);

        refused(PaymentRefusedException.Reason.IN_PROGRESS);
    }

    @ParameterizedTest(name = "a successful payment of {0}p against a frozen 4200p is WRONG_AMOUNT")
    @ValueSource(longs = {4199, 4201, 0, 420000})
    void wrongAmount(long amount) {
        answer(200, body(PAYMENT_ID, amount, REFERENCE, "success", true));

        refused(PaymentRefusedException.Reason.WRONG_AMOUNT);
    }

    @Test
    @DisplayName("the amount is checked against the frozen fee, not the current setting")
    void frozenFee() {
        when(payments.latestCreated(DRAFT, UID)).thenReturn(Optional.of(
            new PaymentRow(ROW.id(), REFERENCE, PAYMENT_ID, 3000, "created", ROW.createdAt())));
        answer(200, body(PAYMENT_ID, 3000, REFERENCE, "success", true));

        assertThat(gate.verify(UID, DRAFT).amountPence()).isEqualTo(3000);
    }

    @Test
    @DisplayName("a successful payment whose reference is not the stored one is OTHER_PAYMENT, and nothing is recorded")
    void wrongReference() {
        answer(200, body(PAYMENT_ID, FEE, "DP-another-draft", "success", true));

        refused(PaymentRefusedException.Reason.OTHER_PAYMENT);
        verify(payments, never()).recordStatus(any(), anyString());
    }

    @Test
    @DisplayName("an answer for another payment id (another draft's payment) is OTHER_PAYMENT")
    void anotherDraftsPaymentId() {
        answer(200, body("another-drafts-payment", FEE, REFERENCE, "success", true));

        refused(PaymentRefusedException.Reason.OTHER_PAYMENT);
    }

    @Test
    @DisplayName("an unreadable body is unavailable, and not read again")
    void unreadable() {
        answer(200, "{\"payment_id\": \"" + PAYMENT_ID + "\"}");

        unavailable();
        assertThat(reads()).isEqualTo(1);
    }

    @ParameterizedTest(name = "a {0} is unavailable and read only once")
    @CsvSource({"404", "401", "400"})
    void clientErrors(int status) {
        answer(status, "{\"code\": \"P0200\", \"description\": \"Not found\"}");

        unavailable();
        assertThat(reads()).isEqualTo(1);
    }

    @Test
    @DisplayName("a 5xx is read once more; two are unavailable")
    void serverErrorTwice() {
        answer(503, "{}");

        unavailable();
        assertThat(reads()).isEqualTo(2);
    }

    @Test
    @DisplayName("one 5xx then an answer is verified on the bounded retry")
    void serverErrorThenSuccess() {
        PAY.stubFor(get(urlPathEqualTo("/v1/payments/" + PAYMENT_ID)).inScenario("retry")
            .whenScenarioStateIs(Scenario.STARTED).willSetStateTo("answered")
            .willReturn(aResponse().withStatus(502)));
        PAY.stubFor(get(urlPathEqualTo("/v1/payments/" + PAYMENT_ID)).inScenario("retry")
            .whenScenarioStateIs("answered").willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody(body(PAYMENT_ID, FEE, REFERENCE, "success", true))));

        assertThat(gate.verify(UID, DRAFT).reference()).isEqualTo(REFERENCE);
        assertThat(reads()).isEqualTo(2);
    }

    @Test
    @DisplayName("a timeout is unavailable after at most two reads")
    void timeout() {
        PAY.stubFor(get(anyUrl()).willReturn(aResponse().withFixedDelay(1500).withStatus(200)
            .withHeader("Content-Type", "application/json")
            .withBody(body(PAYMENT_ID, FEE, REFERENCE, "success", true))));

        unavailable();
        assertThat(reads()).isEqualTo(2);
    }

    @Test
    @DisplayName("a dropped connection is unavailable")
    void connectionReset() {
        PAY.stubFor(get(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        unavailable();
    }

    @Test
    @DisplayName("with no key the gate is unavailable and sends nothing")
    void noKey() {
        gate = gate("");

        unavailable();
        assertThat(reads()).isZero();
    }

    @Test
    @DisplayName("failing to record the status never changes the answer")
    void recordingFailureIgnored() {
        answer("success", true);
        doThrow(new IllegalStateException("db")).when(payments).recordStatus(any(), anyString());

        assertThat(gate.verify(UID, DRAFT).reference()).isEqualTo(REFERENCE);
    }
}
