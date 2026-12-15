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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The default environment: no payment gate is onboarded, so every submit is a safe 503 that writes nothing. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenSubmitUnavailableTest extends CitizenSubmitTestBase {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_citizen_submission");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("DELETE FROM deedpoll_deedpoll");
    }

    @Test
    @DisplayName("with no payment gate configured a complete draft is refused 503 and nothing is written")
    void failsClosed() throws Exception {
        UUID draft = createDraft(completeAnswers());

        mvc.perform(as(post(PATH + "/" + draft + "/submit"))).andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.error").value("Online applications cannot be submitted yet. "
                + "Please try again later."));

        assertThat(cases()).isZero();
        assertThat(submissions()).isZero();
    }
}
