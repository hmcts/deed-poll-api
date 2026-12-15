package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenConfirmationDelivery;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenConfirmationTransactions;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPaymentGate;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPayments;
import uk.gov.hmcts.reform.deedpoll.notify.EmailTemplate;
import uk.gov.hmcts.reform.deedpoll.notify.StubNotify;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The confirmation email a citizen's submit queues (plan 20261207, Task 4): one row beside the case, sent only after
 * the submit commits, once, to the correspondence address, and not part of the case outbox. The template is
 * provisioned here; {@link CitizenConfirmationUnprovisionedTest} is the other half.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenConfirmationTest extends CitizenSubmitTestBase {

    private static final StubNotify NOTIFY = new StubNotify();

    static {
        NOTIFY.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
        registry.add("deedpoll.citizen.payment.stand-in", () -> "true");
        registry.add("notify.api-url", NOTIFY::baseUrl);
        registry.add("notify.api-key", NOTIFY::apiKey);
        registry.add("notify.templates.citizen-confirmation", () -> StubNotify.TEMPLATE_ID);
    }

    @Autowired
    private StandInPayments payments;
    @Autowired
    private CitizenConfirmationDelivery delivery;

    @AfterAll
    static void stopNotify() {
        NOTIFY.stop();
    }

    @BeforeEach
    void clean() {
        NOTIFY.stubDefaults();
        NOTIFY.server().resetRequests();
        jdbc.update("DELETE FROM deedpoll_citizen_submission");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("DELETE FROM deedpoll_deedpoll");
    }

    private void pay(UUID draft, String reference) {
        payments.recordPayment(uid, draft, new StandInPayments.Recorded(reference, true,
            StandInPaymentGate.STAND_IN_FEE_PENCE, "GBP", Instant.parse("2026-12-07T10:00:00Z")));
    }

    private String submit(UUID draft, int expected) throws Exception {
        return mvc.perform(as(post(PATH + "/" + draft + "/submit")))
            .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    }

    private int rows() {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_confirmation", Integer.class);
    }

    @Test
    @DisplayName("a submit queues one confirmation, sent once to the correspondence address after commit")
    void sentOnce() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0101");

        String reference = JsonPath.read(submit(draft, 201), "$.reference");

        assertThat(rows()).isOne();
        assertThat(jdbc.queryForObject("SELECT state FROM deedpoll_citizen_confirmation", String.class))
            .isEqualTo("Sent");
        assertThat(NOTIFY.emailRequests()).hasSize(1);
        JsonNode body = JSON.readTree(NOTIFY.emailRequests().getFirst().getBodyAsString());
        assertThat(body.path("template_id").asText()).isEqualTo(StubNotify.TEMPLATE_ID);
        assertThat(body.path("email_address").asText()).isEqualTo("a.okonkwo@example.com");
        assertThat(body.path("personalisation").path("reference").asText()).isEqualTo(reference);
        assertThat(body.path("personalisation").path("applicant_name").asText()).isEqualTo("Alexandra Okonkwo");
        assertThat(body.path("personalisation").size()).isEqualTo(2);
        assertThat(body.path("reference").asText())
            .isEqualTo(jdbc.queryForObject("SELECT id::text FROM deedpoll_citizen_confirmation", String.class));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"No, I am a legal representative changing a client's name",
        "No, I am completing this form on behalf of someone else, who is unable to complete the form"})
    @DisplayName("a represented submit sends its one confirmation to the submitter, not the representative")
    void representedGoesToTheSubmitter(String branch) throws Exception {
        ObjectNode answers = completeAnswers();
        answers.put("ajyourself_radios_1", branch);
        answers.put("legalrepresentative_text_1", "Priya Shah");
        answers.put("legalrepresentative_email_1", "p.shah@example.com");
        ObjectNode address = answers.putObject("legalrepresentative_address_1");
        address.put("address_line_one", "1 Chambers Lane");
        address.put("city", "London");
        address.put("postcode", "EC4A 1AA");
        address.put("country", "England");
        UUID draft = createDraft(answers);
        pay(draft, "stand-in-0104");

        submit(draft, 201);

        assertThat(NOTIFY.emailRequests()).hasSize(1);
        JsonNode body = JSON.readTree(NOTIFY.emailRequests().getFirst().getBodyAsString());
        assertThat(body.path("email_address").asText()).isEqualTo("a.okonkwo@example.com");
    }

    @Test
    @DisplayName("a replayed submit and a replayed drain send nothing more")
    void replayedSendsNothing() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0102");
        submit(draft, 201);

        submit(draft, 200);
        assertThat(delivery.drain()).isZero();

        assertThat(rows()).isOne();
        assertThat(NOTIFY.emailRequests()).hasSize(1);
    }

    @Test
    @DisplayName("a refused submit queues and sends nothing")
    void refusedQueuesNothing() throws Exception {
        UUID unpaid = createDraft(completeAnswers());
        submit(unpaid, 402);
        var incomplete = completeAnswers();
        incomplete.remove("ajnewname_text_1");
        UUID partial = createDraft(incomplete);
        pay(partial, "stand-in-0103");
        submit(partial, 400);

        assertThat(rows()).isZero();
        assertThat(NOTIFY.emailRequests()).isEmpty();
    }

    @Test
    @DisplayName("a submit rolled back for a used payment queues and sends nothing for the loser")
    void rolledBackQueuesNothing() throws Exception {
        UUID one = createDraft(completeAnswers());
        UUID two = createDraft(completeAnswers());
        pay(one, "stand-in-0104");
        pay(two, "stand-in-0104");
        submit(one, 201);

        submit(two, 409);

        assertThat(rows()).isOne();
        assertThat(cases()).isOne();
        assertThat(NOTIFY.emailRequests()).hasSize(1);
    }

    @Test
    @DisplayName("it is not a caseworker email: no outbox row, and no EmailTemplate carries its key")
    void notACaseworkerEmail() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0105");
        submit(draft, 201);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_notification", Integer.class)).isZero();
        List<String> keys = Arrays.stream(EmailTemplate.values()).map(EmailTemplate::key).toList();
        assertThat(keys).isNotEmpty().doesNotContain(CitizenConfirmationTransactions.TEMPLATE_KEY);
    }

    @Test
    @DisplayName("a temporary refusal is retried by the drain, and the retry sends once")
    void temporaryRefusalRetried() throws Exception {
        NOTIFY.stubSendStatus(429);
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0106");
        submit(draft, 201);
        assertThat(jdbc.queryForObject("SELECT state FROM deedpoll_citizen_confirmation", String.class))
            .isEqualTo("Pending");

        NOTIFY.stubDefaults();
        jdbc.update("UPDATE deedpoll_citizen_confirmation SET next_attempt_at = NULL");

        assertThat(delivery.drain()).isOne();
        assertThat(delivery.drain()).isZero();
        assertThat(jdbc.queryForObject("SELECT state FROM deedpoll_citizen_confirmation", String.class))
            .isEqualTo("Sent");
    }
}
