package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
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
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;

import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** No GOV.UK Pay key is configured: even with a fee set, starting and reading a payment are 503 and send nothing. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenPaymentNotConfiguredTest extends CitizenSubmitTestBase {

    static final WireMockServer PAY = new WireMockServer(WireMockConfiguration.options().dynamicPort());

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
        registry.add("deedpoll.govuk-pay.return-url", () -> "https://deed-poll-web.example.net/payment/return");
    }

    @BeforeEach
    void clean() {
        PAY.resetAll();
        jdbc.update("DELETE FROM deedpoll_citizen_payment");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("UPDATE deedpoll_process_settings SET fee_amount_pence = 4200");
    }

    @AfterEach
    void unsetFee() {
        jdbc.update("UPDATE deedpoll_process_settings SET fee_amount_pence = NULL");
    }

    @Test
    @DisplayName("with no key, start and status are 503 in the fixed words, and nothing is sent or written")
    void noKey() throws Exception {
        UUID draft = createDraft(completeAnswers());

        mvc.perform(as(post(PATH + "/" + draft + "/payment"))).andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error").value("Payments cannot be taken at the moment. Please try again later."));
        mvc.perform(as(get(PATH + "/" + draft + "/payment"))).andExpect(status().isServiceUnavailable());

        PAY.verify(0, anyRequestedFor(anyUrl()));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_payment", Integer.class)).isZero();
    }

    @Test
    @DisplayName("with no key, another citizen's draft is still the 404 rather than the 503")
    void notTheirsFirst() throws Exception {
        UUID draft = createDraft(completeAnswers());
        signIn("citizen-" + UUID.randomUUID());

        mvc.perform(as(post(PATH + "/" + draft + "/payment"))).andExpect(status().isNotFound());
    }
}
