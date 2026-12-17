package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Starting and reading a citizen's payment through the full chain, PostgreSQL and a GOV.UK Pay stub (decision 12: no
 * test calls GOV.UK Pay).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenPaymentControllerTest extends CitizenSubmitTestBase {

    static final WireMockServer PAY = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    static final String KEY = "api_test_not-a-real-key-0123456789";
    static final String RETURN_URL = "https://deed-poll-web.example.net/payment/return";
    static final String NEXT_URL =
        "https://card.payments.service.gov.uk/secure/bb0a272c-8eaf-468d-b3xf-ae5e000d2231";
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
        registry.add("deedpoll.govuk-pay.api-key", () -> KEY);
        registry.add("deedpoll.govuk-pay.return-url", () -> RETURN_URL);
        registry.add("deedpoll.govuk-pay.connect-timeout", () -> "PT1S");
        registry.add("deedpoll.govuk-pay.read-timeout", () -> "PT1S");
    }

    @BeforeEach
    void clean() {
        PAY.resetAll();
        jdbc.update("DELETE FROM deedpoll_citizen_payment");
        jdbc.update("DELETE FROM deedpoll_citizen_submission");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("DELETE FROM deedpoll_deedpoll");
        setFee(FEE);
    }

    @AfterEach
    void unsetFee() {
        setFee(null);
    }

    private void setFee(Integer pence) {
        jdbc.update("UPDATE deedpoll_process_settings SET fee_amount_pence = ?", pence);
    }

    static String fixture(String name) {
        try (InputStream in = CitizenPaymentControllerTest.class.getResourceAsStream("/govuk-pay/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** GOV.UK Pay's create, answering a payment with this id that echoes the reference and amount it was sent. */
    static void answerCreate(String paymentId) throws IOException {
        answerCreate(PAY, paymentId);
    }

    /** The same create answer, on another test's stub. */
    static void answerCreate(WireMockServer pay, String paymentId) throws IOException {
        ObjectNode payment = (ObjectNode) JSON.readTree(fixture("created.json"));
        payment.put("payment_id", paymentId);
        String body = JSON.writeValueAsString(payment)
            .replace("\"DP-3f9c1a7e2b5d4c08\"", "\"{{jsonPath request.body '$.reference'}}\"")
            .replace("\"amount\":4200", "\"amount\":{{jsonPath request.body '$.amount'}}");
        pay.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlPathEqualTo("/v1/payments"))
            .willReturn(aResponse().withStatus(201).withHeader("Content-Type", "application/json").withBody(body)
                .withTransformers("response-template")));
    }

    /** GOV.UK Pay's read of a stored payment, in this state. */
    void answerGet(String paymentId, String status, boolean finished) throws IOException {
        String reference = jdbc.queryForObject(
            "SELECT reference FROM deedpoll_citizen_payment WHERE govuk_payment_id = ?", String.class, paymentId);
        ObjectNode payment = (ObjectNode) JSON.readTree(fixture(finished ? "success.json" : "created.json"));
        payment.put("payment_id", paymentId).put("reference", reference).put("amount", FEE);
        payment.set("state", JSON.createObjectNode().put("status", status).put("finished", finished));
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(
                urlPathEqualTo("/v1/payments/" + paymentId))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody(JSON.writeValueAsString(payment))));
    }

    private String start(UUID draft, int expected) throws Exception {
        MvcResult result = mvc.perform(as(post(PATH + "/" + draft + "/payment")))
            .andExpect(status().is(expected)).andReturn();
        if (expected < 300) {
            assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        }
        return result.getResponse().getContentAsString();
    }

    private String read(UUID draft, int expected) throws Exception {
        return mvc.perform(as(get(PATH + "/" + draft + "/payment"))).andExpect(status().is(expected))
            .andReturn().getResponse().getContentAsString();
    }

    private int creates() {
        return PAY.findAll(postRequestedFor(urlPathEqualTo("/v1/payments"))).size();
    }

    private List<Map<String, Object>> rows() {
        return jdbc.queryForList("SELECT * FROM deedpoll_citizen_payment ORDER BY created_at, id");
    }

    @Test
    @DisplayName("start creates one payment for the frozen fee and answers 201 with where the citizen pays")
    void startCreates() throws Exception {
        UUID draft = createDraft(completeAnswers());
        answerCreate("pay-0000000001");

        String body = start(draft, 201);

        assertThat((String) JsonPath.read(body, "$.state")).isEqualTo("created");
        assertThat((Integer) JsonPath.read(body, "$.amountPence")).isEqualTo(FEE);
        assertThat((String) JsonPath.read(body, "$.nextUrl")).isEqualTo(NEXT_URL);
        List<LoggedRequest> sent = PAY.findAll(postRequestedFor(urlPathEqualTo("/v1/payments")));
        assertThat(sent).hasSize(1);
        var request = JSON.readTree(sent.get(0).getBodyAsString());
        Map<String, Object> row = rows().get(0);
        assertThat(request.get("amount").asInt()).isEqualTo(FEE);
        assertThat(request.get("reference").asText()).isEqualTo(row.get("reference")).matches("DP-[0-9a-f]{20}");
        assertThat(request.get("description").asText()).isEqualTo("Deed poll application fee");
        assertThat(request.get("return_url").asText()).isEqualTo(RETURN_URL + "/" + draft);
        assertThat(request.has("email")).as("no applicant detail is sent").isFalse();
        assertThat(sent.get(0).getHeader("Authorization")).isEqualTo("Bearer " + KEY);
        assertThat(row.get("owner_uid")).isEqualTo(uid);
        assertThat(row.get("draft_id")).isEqualTo(draft);
        assertThat(row.get("govuk_payment_id")).isEqualTo("pay-0000000001");
        assertThat(row.get("amount_pence")).isEqualTo(FEE);
        assertThat(row.get("status")).isEqualTo("created");
        assertThat(body).doesNotContain("pay-0000000001", (String) row.get("reference"), uid);

        var audit = jdbc.queryForMap("SELECT actor_id, actor_name, fields, detail::text AS detail "
            + "FROM deedpoll_audit_event WHERE action = 'CITIZEN_PAYMENT_STARTED' AND entity_id = ?",
            draft.toString());
        assertThat(audit.get("actor_id")).isEqualTo(uid);
        assertThat(audit.get("actor_name")).isEqualTo("Citizen");
        assertThat(audit.get("detail").toString()).contains("\"amountPence\": \"4200\"")
            .doesNotContain("pay-0000000001").doesNotContain((String) row.get("reference"));
    }

    @Test
    @DisplayName("a second start while the payment is in progress answers 200 with its next_url and creates nothing")
    void startIsIdempotent() throws Exception {
        UUID draft = createDraft(completeAnswers());
        answerCreate("pay-0000000002");
        start(draft, 201);
        answerGet("pay-0000000002", "started", false);

        String body = start(draft, 200);

        assertThat((String) JsonPath.read(body, "$.state")).isEqualTo("started");
        assertThat((String) JsonPath.read(body, "$.nextUrl")).isEqualTo(NEXT_URL);
        assertThat(creates()).isEqualTo(1);
        assertThat(rows()).hasSize(1);
        assertThat(rows().get(0).get("status")).isEqualTo("started");
    }

    @Test
    @DisplayName("a payment GOV.UK Pay reports failed, cancelled or errored is replaced by a new one")
    void endedUnpaidIsReplaced() throws Exception {
        String[] ended = {"failed", "cancelled", "error"};
        for (int i = 0; i < ended.length; i++) {
            UUID draft = createDraft(completeAnswers());
            answerCreate("pay-first-" + i);
            start(draft, 201);
            answerGet("pay-first-" + i, ended[i], true);
            answerCreate("pay-second-" + i);

            String body = start(draft, 201);

            assertThat((String) JsonPath.read(body, "$.state")).as(ended[i]).isEqualTo("created");
            assertThat(jdbc.queryForList("SELECT status FROM deedpoll_citizen_payment WHERE draft_id = ? "
                + "ORDER BY created_at, id", String.class, draft)).as(ended[i]).containsExactly(ended[i], "created");
        }
    }

    @Test
    @DisplayName("a paid draft's start answers 200 success with no next_url and creates nothing")
    void alreadyPaid() throws Exception {
        UUID draft = createDraft(completeAnswers());
        answerCreate("pay-0000000003");
        start(draft, 201);
        answerGet("pay-0000000003", "success", true);

        String body = start(draft, 200);

        assertThat((String) JsonPath.read(body, "$.state")).isEqualTo("success");
        assertThat((Object) JsonPath.read(body, "$.nextUrl")).isNull();
        assertThat(creates()).isEqualTo(1);
    }

    @Test
    @DisplayName("a finished payment in a status this service does not know is never replaced")
    void unknownStatusIsNotReplaced() throws Exception {
        UUID draft = createDraft(completeAnswers());
        answerCreate("pay-0000000004");
        start(draft, 201);
        answerGet("pay-0000000004", "refunded-maybe", true);

        start(draft, 503);

        assertThat(creates()).isEqualTo(1);
    }

    @Test
    @DisplayName("a draft submit would refuse is 400 naming journey fields only; nothing is sent or written")
    void unmappableDraftRefused() throws Exception {
        ObjectNode answers = completeAnswers();
        answers.put("legalrepresentative_text_1", "Priya Natarajan");
        UUID draft = createDraft(answers);
        answers.remove("ajnewname_text_3");
        jdbc.update("UPDATE deedpoll_citizen_application SET answers = ?::jsonb WHERE id = ?",
            JSON.writeValueAsString(answers), draft);

        String body = mvc.perform(as(post(PATH + "/" + draft + "/payment"))).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").isString())
            .andReturn().getResponse().getContentAsString();

        List<String> fields = JsonPath.read(body, "$.errors[*].field");
        assertThat(fields).contains("legalrepresentative_text_1", "ajnewname_text_3");
        assertThat(body).doesNotContain("Priya", "Natarajan", "Okonkwo", "a.okonkwo@example.com");
        PAY.verify(0, anyRequestedFor(anyUrl()));
        assertThat(rows()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event "
            + "WHERE action = 'CITIZEN_PAYMENT_STARTED' AND entity_id = ?", Integer.class, draft.toString())).isZero();
    }

    @Test
    @DisplayName("a draft holding no supporting document is 400 on that field; nothing is sent or written")
    void missingEvidenceRefused() throws Exception {
        UUID draft = createDraftWithoutEvidence(completeAnswers());

        String body = mvc.perform(as(post(PATH + "/" + draft + "/payment"))).andExpect(status().isBadRequest())
            .andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<List<String>>read(body, "$.errors[*].field"))
            .containsExactly("ajuploadsupporting_multiupload_1");
        PAY.verify(0, anyRequestedFor(anyUrl()));
        assertThat(rows()).isEmpty();
    }

    @Test
    @DisplayName("a married minor, an 18-year-old and a 16-year-old without the letter are submit's 400; none sent")
    void minorRefusals() throws Exception {
        ObjectNode married = completeMinorAnswers(today().minusYears(12));
        married.put("minorsmaritalstatus_radios_1", "Yes");
        Map<String, UUID> drafts = Map.of(
            "minorsmaritalstatus_radios_1", createDraft(married),
            "minorsdateofbirthandstatus_date_1",
            createDraft(completeMinorAnswers(today().minusYears(18).minusMonths(1))),
            "minorsconsentletter_multiupload_1",
            createDraftWithoutEvidence(completeMinorAnswers(today().minusYears(16).minusMonths(1))));
        holdFile(drafts.get("minorsconsentletter_multiupload_1"), EvidenceField.SUPPORTING_DOCUMENTS);

        for (Map.Entry<String, UUID> refused : drafts.entrySet()) {
            String body = mvc.perform(as(post(PATH + "/" + refused.getValue() + "/payment")))
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
            assertThat(JsonPath.<List<String>>read(body, "$.errors[*].field")).as(refused.getKey())
                .containsExactly(refused.getKey());
            assertThat(body).doesNotContain("Smith", "example.com");
        }
        PAY.verify(0, anyRequestedFor(anyUrl()));
        assertThat(rows()).isEmpty();
    }

    @Test
    @DisplayName("each court-consideration answer submit would refuse is 400 at start on either route; none sent")
    void courtConsiderationRefusals() throws Exception {
        for (ObjectNode route : List.of(completeAnswers(), completeMinorAnswers(today().minusYears(10)))) {
            for (ConsiderationRefusal refusal : considerationRefusals(route)) {
                signIn("citizen-" + UUID.randomUUID());
                UUID draft = createDraft(refusal.answers());

                String body = mvc.perform(as(post(PATH + "/" + draft + "/payment")))
                    .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

                assertThat(JsonPath.<List<String>>read(body, "$.errors[*].field")).as(refusal.name())
                    .containsExactly(refusal.field());
                assertThat(body).doesNotContain("Synthetic", "ddddddddd", "Publish");
            }
        }
        PAY.verify(0, anyRequestedFor(anyUrl()));
        assertThat(rows()).isEmpty();
    }

    @Test
    @DisplayName("a draft answering the court-consideration question starts a payment, as one without it does")
    void courtConsiderationAnsweredStarts() throws Exception {
        UUID draft = createDraft(considering(completeAnswers(), "Synthetic details", "DomesticAbuse"));
        answerCreate("pay-0000000030");

        start(draft, 201);

        assertThat(creates()).isEqualTo(1);
    }

    @Test
    @DisplayName("a complete minor's draft starts a payment as an adult's does")
    void minorStarts() throws Exception {
        UUID draft = createDraft(completeMinorAnswers(today().minusYears(17).minusMonths(1)));
        answerCreate("pay-0000000020");

        String body = start(draft, 201);

        assertThat((String) JsonPath.read(body, "$.state")).isEqualTo("created");
        assertThat(creates()).isEqualTo(1);
        assertThat(rows()).hasSize(1);
    }

    @Test
    @DisplayName("a draft already paid is answered paid even when its answers no longer map")
    void paidDraftIsNotChecked() throws Exception {
        UUID draft = createDraft(completeAnswers());
        answerCreate("pay-0000000009");
        start(draft, 201);
        answerGet("pay-0000000009", "success", true);
        jdbc.update("UPDATE deedpoll_citizen_application SET answers = '{}'::jsonb WHERE id = ?", draft);

        String body = start(draft, 200);

        assertThat((String) JsonPath.read(body, "$.state")).isEqualTo("success");
        assertThat(creates()).isEqualTo(1);
    }

    @Test
    @DisplayName("with no fee set, start is 503, nothing is sent to GOV.UK Pay and nothing is written")
    void feeUnset() throws Exception {
        UUID draft = createDraft(completeAnswers());
        setFee(null);

        mvc.perform(as(post(PATH + "/" + draft + "/payment"))).andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error").value("Payments cannot be taken at the moment. Please try again later."));

        PAY.verify(0, anyRequestedFor(anyUrl()));
        assertThat(rows()).isEmpty();
    }

    @Test
    @DisplayName("a fee changed after a payment started does not change that payment's amount")
    void feeIsFrozen() throws Exception {
        UUID draft = createDraft(completeAnswers());
        answerCreate("pay-0000000005");
        start(draft, 201);
        setFee(9900);
        answerGet("pay-0000000005", "created", false);

        String body = start(draft, 200);

        assertThat((Integer) JsonPath.read(body, "$.amountPence")).isEqualTo(FEE);
        assertThat(rows().get(0).get("amount_pence")).isEqualTo(FEE);
    }

    @Test
    @DisplayName("GOV.UK Pay unreachable or failing at start is 503, and the abandoned claim does not block a retry")
    void unreachable() throws Exception {
        UUID draft = createDraft(completeAnswers());
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlPathEqualTo("/v1/payments"))
            .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        String refused = start(draft, 503);

        assertThat(refused).doesNotContain(KEY).doesNotContain("Connection");
        assertThat(creates()).as("never retried").isEqualTo(1);
        assertThat(rows()).singleElement().satisfies(row -> {
            assertThat(row.get("status")).isEqualTo("not_created");
            assertThat(row.get("govuk_payment_id")).isNull();
        });

        PAY.resetAll();
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlPathEqualTo("/v1/payments"))
            .willReturn(aResponse().withStatus(500).withBody("{\"code\":\"P0999\"}")));
        start(draft, 503);

        PAY.resetAll();
        answerCreate("pay-0000000006");
        start(draft, 201);
        assertThat(jdbc.queryForList("SELECT status FROM deedpoll_citizen_payment ORDER BY created_at, id",
            String.class)).containsExactly("not_created", "not_created", "created");
    }

    @Test
    @DisplayName("GOV.UK Pay unreachable when asked about an existing payment is 503 and creates nothing")
    void unreachableOnRead() throws Exception {
        UUID draft = createDraft(completeAnswers());
        answerCreate("pay-0000000007");
        start(draft, 201);
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v1/payments/pay-0000000007"))
            .willReturn(aResponse().withStatus(503)));

        start(draft, 503);
        read(draft, 503);

        assertThat(creates()).isEqualTo(1);
    }

    @Test
    @DisplayName("a start while another start's create is in flight is 503 and sends nothing; a stale claim is not")
    void claimInFlight() throws Exception {
        UUID draft = createDraft(completeAnswers());
        jdbc.update("INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, reference, amount_pence, status) "
            + "VALUES (?, ?, ?, 'DP-in-flight', 4200, 'creating')", UUID.randomUUID(), uid, draft);

        start(draft, 503);
        PAY.verify(0, anyRequestedFor(anyUrl()));

        jdbc.update("UPDATE deedpoll_citizen_payment SET created_at = now() - interval '10 minutes'");
        answerCreate("pay-0000000008");
        start(draft, 201);
        assertThat(jdbc.queryForList("SELECT status FROM deedpoll_citizen_payment ORDER BY created_at, id",
            String.class)).containsExactly("not_created", "created");
    }

    @Test
    @DisplayName("status answers not_started with no payment, without asking GOV.UK Pay")
    void statusNotStarted() throws Exception {
        UUID draft = createDraft(completeAnswers());

        String body = read(draft, 200);

        assertThat((String) JsonPath.read(body, "$.state")).isEqualTo("not_started");
        assertThat((Object) JsonPath.read(body, "$.amountPence")).isNull();
        PAY.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    @DisplayName("status answers not_started while a start's create is in flight, without asking GOV.UK Pay")
    void statusNotStartedWhileClaimed() throws Exception {
        UUID draft = createDraft(completeAnswers());
        jdbc.update("INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, reference, amount_pence, status) "
            + "VALUES (?, ?, ?, 'DP-in-flight', 4200, 'creating')", UUID.randomUUID(), uid, draft);

        String body = read(draft, 200);

        assertThat((String) JsonPath.read(body, "$.state")).isEqualTo("not_started");
        PAY.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    @DisplayName("status asks GOV.UK Pay and records what it says: in progress with next_url, then success without")
    void statusAsksGovUkPay() throws Exception {
        UUID draft = createDraft(completeAnswers());
        answerCreate("pay-0000000009");
        start(draft, 201);

        answerGet("pay-0000000009", "submitted", false);
        String inProgress = read(draft, 200);
        assertThat((String) JsonPath.read(inProgress, "$.state")).isEqualTo("submitted");
        assertThat((String) JsonPath.read(inProgress, "$.nextUrl")).isEqualTo(NEXT_URL);

        answerGet("pay-0000000009", "success", true);
        String paid = read(draft, 200);
        assertThat((String) JsonPath.read(paid, "$.state")).isEqualTo("success");
        assertThat((Object) JsonPath.read(paid, "$.nextUrl")).isNull();
        assertThat(rows().get(0).get("status")).isEqualTo("success");
        mvc.perform(as(get(PATH + "/" + draft + "/payment"))).andExpect(header().string("Cache-Control",
            org.hamcrest.Matchers.containsString("no-store")));
    }

    @Test
    @DisplayName("a payment GOV.UK Pay reports under another reference is not this draft's: 503, nothing recorded")
    void referenceMismatchOnRead() throws Exception {
        UUID draft = createDraft(completeAnswers());
        answerCreate("pay-0000000010");
        start(draft, 201);
        ObjectNode other = (ObjectNode) JSON.readTree(fixture("success.json"));
        other.put("payment_id", "pay-0000000010").put("reference", "DP-someone-elses");
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v1/payments/pay-0000000010"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                .withBody(JSON.writeValueAsString(other))));

        read(draft, 503);
        start(draft, 503);

        assertThat(rows().get(0).get("status")).isEqualTo("created");
        assertThat(creates()).isEqualTo(1);
    }

    @Test
    @DisplayName("another citizen's draft, an unknown draft and a submitted draft are one 404; nothing is sent")
    void notTheirs() throws Exception {
        UUID draft = createDraft(completeAnswers());
        signIn("citizen-" + UUID.randomUUID());

        String theirs = start(draft, 404);
        String unknown = start(UUID.randomUUID(), 404);
        String theirsRead = read(draft, 404);

        assertThat(theirs).isEqualTo(unknown).isEqualTo(theirsRead);
        signIn((String) jdbc.queryForObject("SELECT owner_uid FROM deedpoll_citizen_application WHERE id = ?",
            String.class, draft));
        jdbc.update("UPDATE deedpoll_citizen_application SET submitted_at = now() WHERE id = ?", draft);
        assertThat(start(draft, 404)).isEqualTo(unknown);
        mvc.perform(as(post(PATH + "/not-a-uuid/payment"))).andExpect(status().isNotFound());
        mvc.perform(as(get(PATH + "/not-a-uuid/payment"))).andExpect(status().isNotFound());
        PAY.verify(0, anyRequestedFor(anyUrl()));
        assertThat(rows()).isEmpty();
    }

    @Test
    @DisplayName("without the citizen's bearer and the web's S2S token the payment routes are 401")
    void needsBothCredentials() throws Exception {
        UUID draft = createDraft(completeAnswers());

        mvc.perform(post(PATH + "/" + draft + "/payment")).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH + "/" + draft + "/payment")).andExpect(status().isUnauthorized());
        PAY.verify(0, anyRequestedFor(anyUrl()));
    }
}
