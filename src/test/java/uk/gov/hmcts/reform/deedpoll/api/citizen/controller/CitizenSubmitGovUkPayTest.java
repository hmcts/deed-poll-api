package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.GovUkPayPaymentGate;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.PaymentGate;

import java.io.IOException;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A citizen's submit through the real gate, end to end against PostgreSQL and a GOV.UK Pay stub (plan 20261208, Task
 * 4): the payment is started through the api, GOV.UK Pay is then asked at submit time, and only a payment it reports
 * successful, for the frozen fee, with this draft's id and reference, makes a case.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenSubmitGovUkPayTest extends CitizenSubmitTestBase {

    static final WireMockServer PAY = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    static final int FEE = 4200;

    static {
        PAY.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
        registry.add("deedpoll.govuk-pay.url", PAY::baseUrl);
        registry.add("deedpoll.govuk-pay.api-key", () -> "api_test_not-a-real-key-submit");
        registry.add("deedpoll.govuk-pay.return-url", () -> "https://deed-poll-web.example.net/payment/return");
        registry.add("deedpoll.govuk-pay.connect-timeout", () -> "PT1S");
        registry.add("deedpoll.govuk-pay.read-timeout", () -> "PT1S");
    }

    @Autowired
    private PaymentGate gate;

    @BeforeEach
    void clean() {
        PAY.resetAll();
        jdbc.update("DELETE FROM deedpoll_citizen_payment");
        jdbc.update("DELETE FROM deedpoll_citizen_confirmation");
        jdbc.update("DELETE FROM deedpoll_citizen_submission");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("DELETE FROM deedpoll_deedpoll");
        jdbc.update("UPDATE deedpoll_process_settings SET fee_amount_pence = ?", FEE);
    }

    @AfterEach
    void unsetFee() {
        jdbc.update("UPDATE deedpoll_process_settings SET fee_amount_pence = NULL");
    }

    /** Starts the draft's payment through the api, GOV.UK Pay's create answering with this id. */
    private void startPayment(UUID draft, String paymentId) throws Exception {
        CitizenPaymentControllerTest.answerCreate(PAY, paymentId);
        mvc.perform(as(post(PATH + "/" + draft + "/payment"))).andExpect(status().isCreated());
    }

    private String reference(String paymentId) {
        return jdbc.queryForObject("SELECT reference FROM deedpoll_citizen_payment WHERE govuk_payment_id = ?",
            String.class, paymentId);
    }

    /** GOV.UK Pay's read of a payment: this id, reference, amount and state. */
    private void answerGet(String paymentId, String answeredId, String reference, long amount, String status,
                           boolean finished) throws IOException {
        ObjectNode payment = (ObjectNode) JSON.readTree(CitizenPaymentControllerTest.fixture("success.json"));
        payment.put("payment_id", answeredId).put("reference", reference).put("amount", amount);
        payment.set("state", JSON.createObjectNode().put("status", status).put("finished", finished));
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v1/payments/" + paymentId))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody(JSON.writeValueAsString(payment))));
    }

    private void answerGet(String paymentId, String status, boolean finished) throws IOException {
        answerGet(paymentId, paymentId, reference(paymentId), FEE, status, finished);
    }

    private String submit(UUID draft, int expected) throws Exception {
        return mvc.perform(as(post(PATH + "/" + draft + "/submit")))
            .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    }

    private int confirmations() {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_confirmation", Integer.class);
    }

    private void assertNothingWritten(UUID draft) {
        assertThat(cases()).isZero();
        assertThat(submissions()).isZero();
        assertThat(confirmations()).isZero();
        assertThat(jdbc.queryForObject("SELECT submitted_at IS NULL FROM deedpoll_citizen_application WHERE id = ?",
            Boolean.class, draft)).isTrue();
    }

    @Test
    @DisplayName("a key selects the real gate")
    void theRealGateIsLive() {
        assertThat(gate).isInstanceOf(GovUkPayPaymentGate.class);
    }

    @Test
    @DisplayName("a paid draft becomes one case with one queued confirmation and the payment's evidence")
    void paidDraftBecomesOneCase(CapturedOutput output) throws Exception {
        UUID draft = createDraft(completeAnswers());
        startPayment(draft, "pay-submit-0001");
        answerGet("pay-submit-0001", "success", true);

        String body = submit(draft, 201);

        assertThat((String) JsonPath.read(body, "$.reference")).startsWith("KBDP");
        assertThat(cases()).isEqualTo(1);
        assertThat(submissions()).isEqualTo(1);
        assertThat(confirmations()).isEqualTo(1);
        var evidence = jdbc.queryForMap("SELECT * FROM deedpoll_citizen_submission");
        assertThat(evidence.get("payment_reference")).isEqualTo(reference("pay-submit-0001"));
        assertThat(evidence.get("payment_amount_pence")).isEqualTo((long) FEE);
        assertThat(evidence.get("payment_currency")).isEqualTo("GBP");
        assertThat(evidence.get("payment_stand_in")).isEqualTo(false);
        assertThat(body).doesNotContain("pay-submit-0001", reference("pay-submit-0001"));
        // The case's Fee reference is GOV.UK Pay's payment id; the merchant reference stays the replay key.
        assertThat(feeReference()).isEqualTo("pay-submit-0001").isNotEqualTo(reference("pay-submit-0001"));
        // Written with the create: one CASE_CREATED holding the value, and no later update.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event WHERE case_id = ?"
            + " AND action = 'CASE_CREATED'", Integer.class, caseId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event WHERE case_id = ?"
            + " AND action = 'CASE_UPDATED'", Integer.class, caseId())).isZero();
        assertThat(jdbc.queryForObject("SELECT v.new_value FROM deedpoll_audit_event_value v"
            + " JOIN deedpoll_audit_event e ON e.id = v.event_id"
            + " WHERE e.case_id = ? AND e.action = 'CASE_CREATED' AND v.field = 'feeReference'",
            String.class, caseId())).isEqualTo("pay-submit-0001");
        assertThat((String) JsonPath.read(caseDetailAsStaff(), "$.feeReference")).isEqualTo("pay-submit-0001");

        // A replay creates nothing and asks GOV.UK Pay nothing more.
        int reads = PAY.getAllServeEvents().size();
        submit(draft, 200);
        assertThat(cases()).isEqualTo(1);
        assertThat(PAY.getAllServeEvents()).hasSize(reads);
        assertThat(feeReference()).isEqualTo("pay-submit-0001");
        // A log line carries at most the payment's last four characters.
        assertThat(output.getAll()).doesNotContain("pay-submit-0001", reference("pay-submit-0001"));
    }

    @Test
    @DisplayName("a fee changed after the payment started still accepts the frozen amount")
    void feeChangedAfterStart() throws Exception {
        UUID draft = createDraft(completeAnswers());
        startPayment(draft, "pay-submit-0002");
        jdbc.update("UPDATE deedpoll_process_settings SET fee_amount_pence = 9900");
        answerGet("pay-submit-0002", "success", true);

        submit(draft, 201);

        assertThat(cases()).isEqualTo(1);
    }

    @Test
    @DisplayName("no payment started is 402 and GOV.UK Pay is not asked")
    void noPayment() throws Exception {
        UUID draft = createDraft(completeAnswers());

        submit(draft, 402);

        assertNothingWritten(draft);
        assertThat(PAY.getAllServeEvents()).isEmpty();
    }

    @Test
    @DisplayName("a payment still in progress is 402 and writes nothing")
    void unpaid() throws Exception {
        UUID draft = createDraft(completeAnswers());
        startPayment(draft, "pay-submit-0003");
        answerGet("pay-submit-0003", "submitted", false);

        submit(draft, 402);

        assertNothingWritten(draft);
    }

    @Test
    @DisplayName("a failed payment is 402 and writes nothing")
    void failed() throws Exception {
        UUID draft = createDraft(completeAnswers());
        startPayment(draft, "pay-submit-0004");
        answerGet("pay-submit-0004", "failed", true);

        submit(draft, 402);

        assertNothingWritten(draft);
    }

    @Test
    @DisplayName("a successful payment for another amount is 402 and writes nothing")
    void amountMismatch() throws Exception {
        UUID draft = createDraft(completeAnswers());
        startPayment(draft, "pay-submit-0005");
        answerGet("pay-submit-0005", "pay-submit-0005", reference("pay-submit-0005"), FEE - 1, "success", true);

        submit(draft, 402);

        assertNothingWritten(draft);
    }

    @Test
    @DisplayName("GOV.UK Pay answering with another draft's paid payment is 402 and writes nothing")
    void otherDraftsPayment() throws Exception {
        UUID paid = createDraft(completeAnswers());
        startPayment(paid, "pay-submit-0006");
        UUID unpaid = createDraft(completeAnswers());
        startPayment(unpaid, "pay-submit-0007");
        // The unpaid draft's read answers with the paid draft's payment.
        answerGet("pay-submit-0007", "pay-submit-0006", reference("pay-submit-0006"), FEE, "success", true);

        submit(unpaid, 402);

        assertNothingWritten(unpaid);
    }

    @Test
    @DisplayName("another citizen cannot submit with this citizen's paid draft")
    void anotherCitizen() throws Exception {
        UUID draft = createDraft(completeAnswers());
        startPayment(draft, "pay-submit-0008");
        answerGet("pay-submit-0008", "success", true);
        String owner = uid;

        signIn("citizen-" + UUID.randomUUID());
        submit(draft, 404);

        signIn(owner);
        assertNothingWritten(draft);
    }

    @Test
    @DisplayName("GOV.UK Pay unreachable at submit is 503 and writes nothing")
    void unreachable() throws Exception {
        UUID draft = createDraft(completeAnswers());
        startPayment(draft, "pay-submit-0009");
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(anyUrl())
            .willReturn(aResponse().withStatus(500)));

        submit(draft, 503);

        assertNothingWritten(draft);
    }
}
