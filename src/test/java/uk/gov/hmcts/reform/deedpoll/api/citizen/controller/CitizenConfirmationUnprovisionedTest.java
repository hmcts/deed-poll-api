package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import uk.gov.hmcts.reform.deedpoll.notify.StubNotify;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** With the confirmation template unprovisioned (the default), a submit writes a visible skip and sends nothing. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenConfirmationUnprovisionedTest extends CitizenSubmitTestBase {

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
    }

    @Autowired
    private StandInPayments payments;
    @Autowired
    private CitizenConfirmationDelivery delivery;
    @Autowired
    private CitizenConfirmationTransactions transactions;

    @AfterAll
    static void stopNotify() {
        NOTIFY.stop();
    }

    @BeforeEach
    void clean() {
        NOTIFY.stubDefaults();
        jdbc.update("DELETE FROM deedpoll_citizen_submission");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("DELETE FROM deedpoll_deedpoll");
    }

    @Test
    @DisplayName("an unprovisioned template writes a Skipped row, sends nothing and is never a retry loop")
    void skipped() throws Exception {
        assertThat(transactions.isProvisioned()).isFalse();
        UUID draft = createDraft(completeAnswers());
        payments.recordPayment(uid, draft, new StandInPayments.Recorded("stand-in-0201", true,
            StandInPaymentGate.STAND_IN_FEE_PENCE, "GBP", Instant.parse("2026-12-07T10:00:00Z")));

        mvc.perform(as(post(PATH + "/" + draft + "/submit"))).andExpect(status().isCreated());

        assertThat(jdbc.queryForObject("SELECT state FROM deedpoll_citizen_confirmation", String.class))
            .isEqualTo("Skipped");
        assertThat(delivery.drain()).isZero();
        assertThat(NOTIFY.emailRequests()).isEmpty();
    }
}
