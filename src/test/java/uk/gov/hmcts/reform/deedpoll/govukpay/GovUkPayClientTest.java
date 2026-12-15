package uk.gov.hmcts.reform.deedpoll.govukpay;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The GOV.UK Pay client against a stub (decision 12: no test calls GOV.UK Pay). What it sends, what it reads, and
 * which answers are failures; and that no failure carries the key, a body, the {@code next_url} or a whole payment id.
 */
class GovUkPayClientTest {

    private static final WireMockServer PAY = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEY = "api_test_not-a-real-key-0123456789";
    private static final String PAYMENT_ID = "hu20sqlact5260q2nanm0q8u93";
    private static final String NEXT_URL =
        "https://card.payments.service.gov.uk/secure/bb0a272c-8eaf-468d-b3xf-ae5e000d2231";
    private static final NewGovUkPayment NEW_PAYMENT = new NewGovUkPayment(4200, "DP-3f9c1a7e2b5d4c08",
        "Deed poll application fee", "https://deed-poll-web.aat.platform.hmcts.net/payment/return/draft-1");

    @BeforeAll
    static void startPay() {
        PAY.start();
    }

    @AfterAll
    static void stopPay() {
        PAY.stop();
    }

    @BeforeEach
    void resetPay() {
        PAY.resetAll();
    }

    private static GovUkPayClient client() {
        return client(PAY.baseUrl(), KEY);
    }

    private static GovUkPayClient client(String url, String key) {
        return new GovUkPayClient(new GovUkPayProperties(url, key, null, Duration.ofSeconds(1),
            Duration.ofSeconds(1)));
    }

    private static String fixture(String name) {
        try (InputStream in = GovUkPayClientTest.class.getResourceAsStream("/govuk-pay/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String withState(String status, boolean finished) throws IOException {
        ObjectNode payment = (ObjectNode) JSON.readTree(fixture("success.json"));
        ObjectNode state = JSON.createObjectNode().put("status", status).put("finished", finished);
        payment.set("state", state);
        return JSON.writeValueAsString(payment);
    }

    private static void answerCreate(int status, String body) {
        PAY.stubFor(post(urlPathEqualTo("/v1/payments")).willReturn(aResponse().withStatus(status)
            .withHeader("Content-Type", "application/json").withBody(body)));
    }

    private static void answerGet(int status, String body) {
        PAY.stubFor(get(urlPathEqualTo("/v1/payments/" + PAYMENT_ID)).willReturn(aResponse().withStatus(status)
            .withHeader("Content-Type", "application/json").withBody(body)));
    }

    private static void assertSafe(GovUkPayUnavailable failure) {
        assertThat(failure.getMessage()).doesNotContain(KEY, PAYMENT_ID, NEXT_URL, "DP-3f9c1a7e2b5d4c08");
        assertThat(failure.getCause()).isNull();
    }

    @Test
    @DisplayName("create sends the key as a bearer and exactly the four fields, and reads the created payment")
    void createSendsTheBodyAndReadsTheAnswer() {
        answerCreate(201, fixture("created.json"));

        GovUkPayment payment = client().create(NEW_PAYMENT);

        PAY.verify(1, postRequestedFor(urlPathEqualTo("/v1/payments"))
            .withHeader("Authorization", equalTo("Bearer " + KEY))
            .withHeader("Content-Type", equalTo("application/json"))
            .withRequestBody(equalToJson("""
                {"amount":4200,"reference":"DP-3f9c1a7e2b5d4c08","description":"Deed poll application fee",
                 "return_url":"https://deed-poll-web.aat.platform.hmcts.net/payment/return/draft-1"}""")));
        assertThat(payment).isEqualTo(new GovUkPayment(PAYMENT_ID, 4200, "DP-3f9c1a7e2b5d4c08",
            GovUkPayStatus.CREATED, false, NEXT_URL));
    }

    @Test
    @DisplayName("get reads a paid payment, which has no next_url")
    void getReadsAPaidPayment() {
        answerGet(200, fixture("success.json"));

        GovUkPayment payment = client().get(PAYMENT_ID);

        PAY.verify(getRequestedFor(urlPathEqualTo("/v1/payments/" + PAYMENT_ID))
            .withHeader("Authorization", equalTo("Bearer " + KEY)));
        assertThat(payment.succeeded()).isTrue();
        assertThat(payment.finished()).isTrue();
        assertThat(payment.nextUrl()).isNull();
        assertThat(payment.amountPence()).isEqualTo(4200);
        assertThat(payment.reference()).isEqualTo("DP-3f9c1a7e2b5d4c08");
    }

    @ParameterizedTest
    @EnumSource(value = GovUkPayStatus.class, names = "UNKNOWN", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("every documented status is read as itself, and only success is succeeded")
    void everyDocumentedStatusIsRead(GovUkPayStatus status) throws IOException {
        answerGet(200, withState(status.wire(), status.ordinal() >= GovUkPayStatus.SUCCESS.ordinal()));

        GovUkPayment payment = client().get(PAYMENT_ID);

        assertThat(payment.status()).isEqualTo(status);
        assertThat(payment.succeeded()).isEqualTo(status == GovUkPayStatus.SUCCESS);
    }

    @Test
    @DisplayName("a status GOV.UK Pay adds later reads as unknown, never as success, and does not fail the read")
    void anUndocumentedStatusIsUnknown() throws IOException {
        answerGet(200, withState("refunded_in_future", true));

        GovUkPayment payment = client().get(PAYMENT_ID);

        assertThat(payment.status()).isEqualTo(GovUkPayStatus.UNKNOWN);
        assertThat(payment.succeeded()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403, 404, 409, 422, 429, 500, 502, 503})
    @DisplayName("any non-2xx answer is unavailable with its status, and never quotes the body")
    void non2xxAnswerIsUnavailable(int status) {
        answerGet(status, "{\"code\":\"P0000\",\"description\":\"" + PAYMENT_ID + " " + KEY + "\"}");

        assertThatThrownBy(() -> client().get(PAYMENT_ID))
            .isInstanceOfSatisfying(GovUkPayUnavailable.class, failure -> {
                assertThat(failure.status()).isEqualTo(status);
                assertThat(failure.notFound()).isEqualTo(status == 404);
                assertSafe(failure);
            });
    }

    @Test
    @DisplayName("a create refused by GOV.UK Pay is unavailable, and is sent once")
    void refusedCreateIsSentOnce() {
        answerCreate(500, "{}");

        assertThatThrownBy(() -> client().create(NEW_PAYMENT)).isInstanceOf(GovUkPayUnavailable.class);

        PAY.verify(1, postRequestedFor(urlPathEqualTo("/v1/payments")));
    }

    @Test
    @DisplayName("a reset connection during a create is unavailable, and the create is not re-sent")
    void resetCreateIsNotResent() {
        PAY.stubFor(post(urlPathEqualTo("/v1/payments"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        assertThatThrownBy(() -> client().create(NEW_PAYMENT))
            .isInstanceOfSatisfying(GovUkPayUnavailable.class, failure -> {
                assertThat(failure.status()).isNull();
                assertSafe(failure);
            });

        PAY.verify(1, postRequestedFor(urlPathEqualTo("/v1/payments")));
    }

    @Test
    @DisplayName("a redirect is not followed: the key is never sent elsewhere, and a 3xx is no answer")
    void redirectIsNotFollowed() {
        PAY.stubFor(get(urlPathEqualTo("/v1/payments/" + PAYMENT_ID)).willReturn(aResponse().withStatus(302)
            .withHeader("Location", PAY.baseUrl() + "/elsewhere")));
        PAY.stubFor(get(urlPathEqualTo("/elsewhere")).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json").withBody(fixture("success.json"))));

        assertThatThrownBy(() -> client().get(PAYMENT_ID))
            .isInstanceOfSatisfying(GovUkPayUnavailable.class, failure -> assertThat(failure.status()).isEqualTo(302));

        PAY.verify(0, getRequestedFor(urlPathEqualTo("/elsewhere")));
    }

    @Test
    @DisplayName("an answer slower than the read timeout is unavailable")
    void slowAnswerTimesOut() {
        PAY.stubFor(get(urlPathEqualTo("/v1/payments/" + PAYMENT_ID)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json").withBody(fixture("success.json"))
            .withFixedDelay(2500)));

        assertThatThrownBy(() -> client().get(PAYMENT_ID))
            .isInstanceOfSatisfying(GovUkPayUnavailable.class, failure -> {
                assertThat(failure.status()).isNull();
                assertSafe(failure);
            });
    }

    @Test
    @DisplayName("an unreachable GOV.UK Pay is unavailable, without the URL (which carries the payment id)")
    void anUnreachableGovUkPayIsUnavailable() throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        assertThatThrownBy(() -> client("http://localhost:" + port, KEY).get(PAYMENT_ID))
            .isInstanceOfSatisfying(GovUkPayUnavailable.class, GovUkPayClientTest::assertSafe);
    }

    private static final String ID = "\"payment_id\":\"p\",";
    private static final String REF = "\"reference\":\"r\",";
    private static final String PAID = "\"state\":{\"status\":\"success\",\"finished\":true}";
    private static final String OPEN = "\"state\":{\"status\":\"created\",\"finished\":false},";

    @ParameterizedTest
    @ValueSource(strings = {
        "not json",
        "[]",
        "{}",
        "{" + ID + "\"amount\":42.5," + REF + PAID + "}",
        "{" + ID + "\"amount\":\"4200\"," + REF + PAID + "}",
        "{" + ID + "\"amount\":-1," + REF + PAID + "}",
        "{\"payment_id\":\"\",\"amount\":4200," + REF + PAID + "}",
        "{" + ID + "\"amount\":4200," + PAID + "}",
        "{" + ID + "\"amount\":4200,\"reference\":\"r\"}",
        "{" + ID + "\"amount\":4200," + REF + "\"state\":{\"finished\":true}}",
        "{" + ID + "\"amount\":4200," + REF + "\"state\":{\"status\":\"success\",\"finished\":\"yes\"}}",
        "{" + ID + "\"amount\":4200," + REF + OPEN + "\"_links\":{\"next_url\":{\"href\":\"http://card.example\"}}}",
        "{" + ID + "\"amount\":4200," + REF + OPEN + "\"_links\":{\"next_url\":{}}}"
    })
    @DisplayName("a body that is not a readable payment is unavailable, not a guess")
    void anUnreadableBodyIsUnavailable(String body) {
        answerGet(200, body);

        assertThatThrownBy(() -> client().get(PAYMENT_ID))
            .isInstanceOfSatisfying(GovUkPayUnavailable.class, failure -> assertThat(failure.status()).isNull());
    }

    @Test
    @DisplayName("an empty 2xx body is unavailable")
    void anEmptyBodyIsUnavailable() {
        answerGet(200, "");

        assertThatThrownBy(() -> client().get(PAYMENT_ID)).isInstanceOf(GovUkPayUnavailable.class);
    }

    @Test
    @DisplayName("an oversized body is unavailable rather than read whole")
    void anOversizedBodyIsUnavailable() {
        answerGet(200, "{\"padding\":\"" + "x".repeat(GovUkPayClient.MAX_BODY_BYTES) + "\"}");

        assertThatThrownBy(() -> client().get(PAYMENT_ID)).isInstanceOf(GovUkPayUnavailable.class);
    }

    @Test
    @DisplayName("with no key, nothing is sent at all")
    void noKeySendsNothing() {
        answerCreate(201, fixture("created.json"));
        GovUkPayClient unconfigured = client(PAY.baseUrl(), "");

        assertThat(unconfigured.configured()).isFalse();
        assertThatThrownBy(() -> unconfigured.create(NEW_PAYMENT)).isInstanceOf(GovUkPayUnavailable.class);
        assertThatThrownBy(() -> unconfigured.get(PAYMENT_ID)).isInstanceOf(GovUkPayUnavailable.class);

        PAY.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    @DisplayName("a payment prints only its id's last four characters and its state: never next_url or reference")
    void paymentPrintsNoSecret() {
        GovUkPayment payment = new GovUkPayment(PAYMENT_ID, 4200, "DP-3f9c1a7e2b5d4c08", GovUkPayStatus.CREATED,
            false, NEXT_URL);

        assertThat(payment.toString()).contains("…8u93", "created")
            .doesNotContain(PAYMENT_ID, NEXT_URL, "DP-3f9c1a7e2b5d4c08");
        assertThat(GovUkPayment.lastFour(PAYMENT_ID)).isEqualTo("…8u93");
        assertThat(GovUkPayment.lastFour(null)).isEqualTo("(none)");
        assertThat(NEW_PAYMENT.toString()).doesNotContain("DP-3f9c1a7e2b5d4c08", "deed-poll-web");
    }
}
