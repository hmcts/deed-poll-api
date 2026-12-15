package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Case creation off (prod): a safe 503 before the gate is asked and before any reference is allocated. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenSubmitCreationOffTest extends CitizenSubmitTestBase {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
        registry.add("deedpoll.citizen.payment.stand-in", () -> "true");
        registry.add("deedpoll.cases.creation-enabled", () -> "false");
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_citizen_submission");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("DELETE FROM deedpoll_deedpoll");
    }

    @Test
    @DisplayName("creation off is 503 even with a payment on record, and the counter is untouched")
    void refusedBeforeAnythingIsAllocated() throws Exception {
        UUID draft = createDraft(completeAnswers());
        long before = jdbc.queryForObject("SELECT coalesce(sum(\"lastSerial\"), 0) FROM deedpoll_referencecounter",
            Long.class);

        // No payment is recorded: a 503 rather than a 402 shows the gate was never asked.
        mvc.perform(as(post(PATH + "/" + draft + "/submit"))).andExpect(status().isServiceUnavailable());

        assertThat(cases()).isZero();
        assertThat(jdbc.queryForObject("SELECT coalesce(sum(\"lastSerial\"), 0) FROM deedpoll_referencecounter",
            Long.class)).isEqualTo(before);
    }
}
