package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPaymentGate;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPayments;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Fee reference of an online case is read-only to staff (ADR-0015), and the case details say so in
 * {@code readOnlyFields}; a paper case's stays editable. Through the full chain and PostgreSQL.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OnlineCaseFeeReferenceTest extends CitizenSubmitTestBase {

    private static final String PAYMENT = "stand-in-online-1";
    private static final String REFUSAL =
        "The fee reference of an online application is its GOV.UK Pay payment ID and cannot be changed.";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
        registry.add("deedpoll.citizen.payment.stand-in", () -> "true");
    }

    @Autowired
    private StandInPayments payments;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_citizen_submission");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("DELETE FROM deedpoll_deedpoll");
    }

    /** A paid draft submitted, so the one case is an online case with its payment id as the Fee reference. */
    private void submitOnlineCase() throws Exception {
        UUID draft = createDraft(completeAnswers());
        payments.recordPayment(uid, draft, new StandInPayments.Recorded(PAYMENT, true,
            StandInPaymentGate.STAND_IN_FEE_PENCE, "GBP", Instant.parse("2026-12-09T10:00:00Z")));
        mvc.perform(as(post(PATH + "/" + draft + "/submit"))).andExpect(status().isCreated());
        assertThat(feeReference()).isEqualTo(PAYMENT);
    }

    private ResultActions patchAsStaff(String body) throws Exception {
        IDAM.stubUserInfo(StubIdam.SUBJECT, "A Caseworker", List.of("caseworker-deedpoll"));
        try {
            return mvc.perform(patch("/caseworker/cases/" + caseId())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + IDAM.accessToken())
                .contentType("application/json").content(body));
        } finally {
            signIn(uid);
        }
    }

    private int caseUpdates() {
        return jdbc.queryForObject(
            "SELECT count(*) FROM deedpoll_audit_event WHERE action = 'CASE_UPDATED' AND case_id = ?",
            Integer.class, caseId());
    }

    private String stored(String column) {
        return jdbc.queryForObject("SELECT \"" + column + "\" FROM deedpoll_deedpoll", String.class);
    }

    @Test
    @DisplayName("an online case's details list feeReference as read-only")
    void onlineCaseListsFeeReference() throws Exception {
        submitOnlineCase();

        List<String> readOnly = JsonPath.read(caseDetailAsStaff(), "$.readOnlyFields");
        assertThat(readOnly).containsExactly("feeReference", "citizenConsiderations", "citizenConsiderationDetails");
    }

    @Test
    @DisplayName("a changed Fee reference on an online case is 400 on feeReference and writes nothing")
    void changedValueIsRefused() throws Exception {
        submitOnlineCase();
        int updates = caseUpdates();

        patchAsStaff("{\"feeReference\": \"typed-by-staff\", \"newSurname\": \"Changed\"}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("feeReference"))
            .andExpect(jsonPath("$.errors[0].message").value(REFUSAL));

        assertThat(feeReference()).isEqualTo(PAYMENT);
        assertThat(stored("newSurname")).isEqualTo("Okonkwo");
        assertThat(caseUpdates()).isEqualTo(updates);
    }

    @Test
    @DisplayName("an explicit null Fee reference on an online case is refused the same way")
    void nullIsRefused() throws Exception {
        submitOnlineCase();
        int updates = caseUpdates();

        patchAsStaff("{\"feeReference\": null}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("feeReference"));

        assertThat(feeReference()).isEqualTo(PAYMENT);
        assertThat(caseUpdates()).isEqualTo(updates);
    }

    @Test
    @DisplayName("the stored Fee reference sent back with another change saves, as admin's edit form sends it")
    void sameValueSaves() throws Exception {
        submitOnlineCase();
        int updates = caseUpdates();

        patchAsStaff("{\"feeReference\": \"" + PAYMENT + "\", \"newSurname\": \"Changed\"}")
            .andExpect(status().isOk());

        assertThat(feeReference()).isEqualTo(PAYMENT);
        assertThat(stored("newSurname")).isEqualTo("Changed");
        assertThat(caseUpdates()).isEqualTo(updates + 1);
    }

    @Test
    @DisplayName("an earlier online case with no Fee reference saves a null one and refuses a typed one")
    void earlierOnlineCaseWithNoFeeReference() throws Exception {
        submitOnlineCase();
        // Cases submitted before this change keep an empty Fee reference, with no backfill.
        jdbc.update("UPDATE deedpoll_deedpoll SET \"feeReference\" = NULL");

        patchAsStaff("{\"feeReference\": null, \"newSurname\": \"Changed\"}").andExpect(status().isOk());
        assertThat(stored("newSurname")).isEqualTo("Changed");

        patchAsStaff("{\"feeReference\": \"typed-by-staff\"}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("feeReference"));
        assertThat(feeReference()).isNull();

        // An empty string is not the stored null, so it is refused too: admin sends a null or omits the key.
        patchAsStaff("{\"feeReference\": \"\"}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("feeReference"));
        assertThat(feeReference()).isNull();
    }

    @Test
    @DisplayName("any other field on an online case saves")
    void otherFieldSaves() throws Exception {
        submitOnlineCase();

        patchAsStaff("{\"newSurname\": \"Changed\"}").andExpect(status().isOk());

        assertThat(stored("newSurname")).isEqualTo("Changed");
        assertThat(feeReference()).isEqualTo(PAYMENT);
    }

    @Test
    @DisplayName("a case no submission names is a paper case: only the citizen answers are read-only, and its Fee "
        + "reference changes")
    void paperCaseStaysEditable() throws Exception {
        submitOnlineCase();
        // Without its submission row the same case is, by the rule's own definition, not an online case.
        jdbc.update("DELETE FROM deedpoll_citizen_submission");

        List<String> readOnly = JsonPath.read(caseDetailAsStaff(), "$.readOnlyFields");
        assertThat(readOnly).containsExactly("citizenConsiderations", "citizenConsiderationDetails");

        patchAsStaff("{\"feeReference\": \"PAPER-123\"}").andExpect(status().isOk());
        assertThat(feeReference()).isEqualTo("PAPER-123");

        patchAsStaff("{\"feeReference\": null}").andExpect(status().isOk());
        assertThat(feeReference()).isNull();
    }

    @Test
    @DisplayName("a staff PATCH naming either citizen answer is 400 on that field and writes nothing")
    void citizenAnswersCannotBePatched() throws Exception {
        submitOnlineCase();
        int updates = caseUpdates();

        patchAsStaff("{\"citizenConsiderations\": [\"Other\"], \"newSurname\": \"Changed\"}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("citizenConsiderations"));
        patchAsStaff("{\"citizenConsiderationDetails\": null}")
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("citizenConsiderationDetails"));

        assertThat(caseUpdates()).isEqualTo(updates);
        assertThat(stored("newSurname")).isNotEqualTo("Changed");
    }

    @Test
    @DisplayName("a staff create naming a citizen answer is 400 on that field and creates nothing")
    void citizenAnswersCannotBeCreatedByStaff() throws Exception {
        IDAM.stubUserInfo(StubIdam.SUBJECT, "A Caseworker", List.of("caseworker-deedpoll"));
        try {
            mvc.perform(post("/caseworker/cases")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + IDAM.accessToken())
                    .contentType("application/json")
                    .content("{\"type\": \"Adult\", \"dateReceived\": \"2026-12-01\", "
                        + "\"citizenConsiderations\": []}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("citizenConsiderations"));
        } finally {
            signIn(uid);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_deedpoll", Integer.class)).isZero();
    }
}
