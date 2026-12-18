package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.JsonPath;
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
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenSubmitService;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPaymentGate;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPayments;
import uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Submit queues a draft's evidence for its new case, and refuses a draft missing the evidence its route needs (plan
 * 20261214-citizen-5a, decision 6), with the stand-in gate, through the full chain and PostgreSQL.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenSubmitEvidenceTest extends CitizenSubmitTestBase {

    private static final String SUPPORTING_TYPE = EvidenceField.SUPPORTING_DOCUMENTS.documentTypeId();
    private static final String CONSENT_TYPE = EvidenceField.CONSENT_LETTER.documentTypeId();
    private static final String COURT_TYPE = "052f5cf9-2a97-50d6-b868-26956c12dfdf";
    private static final String MINOR_LETTER_TYPE = "84a9c547-5ea7-5413-b032-fca38c2113ba";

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
    @Autowired
    private CitizenSubmitService service;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_citizen_submission");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("DELETE FROM deedpoll_deedpoll");
    }

    private void pay(UUID draft, String reference) {
        payments.recordPayment(uid, draft, new StandInPayments.Recorded(reference, true,
            StandInPaymentGate.STAND_IN_FEE_PENCE, "GBP", Instant.parse("2026-12-14T10:00:00Z")));
    }

    private String submit(UUID draft, int expected) throws Exception {
        return mvc.perform(as(post(PATH + "/" + draft + "/submit")))
            .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
    }

    private static ObjectNode onBehalf() {
        ObjectNode answers = completeAnswers();
        answers.put("ajyourself_radios_1", ON_BEHALF);
        answers.put("legalrepresentative_text_1", "Priya Shah");
        answers.put("legalrepresentative_email_1", "p.shah@example.com");
        ObjectNode address = answers.putObject("legalrepresentative_address_1");
        address.put("address_line_one", "1 Chambers Lane");
        address.put("city", "London");
        address.put("postcode", "EC4A 1AA");
        address.put("country", "England");
        return answers;
    }

    private int queueRows() {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_evidence", Integer.class);
    }

    private List<String> errorFields(String body) {
        return JsonPath.read(body, "$.errors[*].field");
    }

    @Test
    @DisplayName("a paid submit queues every live file for its case, with its field's type; removed files stay out")
    void queuesLiveFiles() throws Exception {
        UUID draft = createDraft(onBehalf());
        final String extra = holdFile(draft, EvidenceField.SUPPORTING_DOCUMENTS);
        String removed = holdFile(draft, EvidenceField.SUPPORTING_DOCUMENTS);
        jdbc.update("UPDATE deedpoll_ownedstage SET state = 'Removed' WHERE id = ?", removed);
        jdbc.update("DELETE FROM deedpoll_stagedpayload WHERE id = ?", removed);
        pay(draft, "stand-in-e001");

        submit(draft, 201);

        String caseId = caseId();
        List<Map<String, Object>> stages = jdbc.queryForList("""
            SELECT s.id, s.state, s."caseId", s."documentTypeId", s.field, s."documentId",
                   (SELECT count(*) FROM deedpoll_stagedpayload p WHERE p.id = s.id) AS payloads
              FROM deedpoll_ownedstage s WHERE s."ownerKind" = 'DRAFT' AND s."ownerId" = ? AND s.state = 'Queued'
            """, draft.toString());
        assertThat(stages).hasSize(3).allSatisfy(stage -> {
            assertThat(stage.get("caseId")).isEqualTo(caseId);
            assertThat(stage.get("documentId")).isNull();
            assertThat(stage.get("payloads")).as("the bytes are kept for the attachment job").isEqualTo(1L);
            assertThat(stage.get("documentTypeId")).isEqualTo(
                EvidenceField.of((String) stage.get("field")).orElseThrow().documentTypeId());
        });
        assertThat(stages).extracting(stage -> stage.get("documentTypeId"))
            .containsExactlyInAnyOrder(SUPPORTING_TYPE, SUPPORTING_TYPE, CONSENT_TYPE);
        assertThat(stages).extracting(stage -> stage.get("id")).contains(extra).doesNotContain(removed);
        assertThat(stageStates(draft)).containsEntry(removed, "Removed");

        List<Map<String, Object>> queue = jdbc.queryForList("""
            SELECT e.state, e.attempts, e.case_id, e.lease_owner, e.outcome, s."ownerId"
              FROM deedpoll_citizen_evidence e JOIN deedpoll_ownedstage s ON s.id = e.stage_id
            """);
        assertThat(queue).hasSize(3).allSatisfy(row -> {
            assertThat(row).containsEntry("state", "Waiting").containsEntry("attempts", 0)
                .containsEntry("case_id", caseId).containsEntry("ownerId", draft.toString());
            assertThat(row.get("lease_owner")).isNull();
            assertThat(row.get("outcome")).isNull();
        });

        Map<String, Object> event = jdbc.queryForMap("""
            SELECT actor_id, actor_name, case_id, entity_id, fields::text AS fields, detail::text AS detail
              FROM deedpoll_audit_event WHERE action = 'CITIZEN_EVIDENCE_QUEUED' AND entity_id = ?
            """, draft.toString());
        assertThat(event).containsEntry("actor_id", uid).containsEntry("actor_name", "Citizen")
            .containsEntry("case_id", caseId).containsEntry("entity_id", draft.toString());
        assertThat(((String) event.get("detail")).replace(" ", "")).contains("\"fileCount\":\"3\"");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event e WHERE e::text LIKE ? "
            + "AND (e.case_id = ? OR e.entity_id = ?)", Integer.class, "%synthetic%", caseId, draft.toString()))
            .as("no file name is audited").isZero();
    }

    @Test
    @DisplayName("a replayed submit queues nothing new, even a file staged on the draft since")
    void replayQueuesNothing() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-e002");
        submit(draft, 201);
        assertThat(queueRows()).isEqualTo(1);
        String late = holdFile(draft, EvidenceField.SUPPORTING_DOCUMENTS);

        submit(draft, 200);

        assertThat(queueRows()).isEqualTo(1);
        assertThat(stageStates(draft)).containsEntry(late, "Staged");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event "
            + "WHERE action = 'CITIZEN_EVIDENCE_QUEUED' AND entity_id = ?", Integer.class, draft.toString()))
            .isEqualTo(1);
    }

    @Test
    @DisplayName("a submit that fails after the case is created queues nothing and leaves every file Staged")
    void failureAfterTheGateQueuesNothing() throws Exception {
        UUID draft = createDraft(onBehalf());
        pay(draft, "stand-in-e003");
        // The last write of the submit's transaction fails, after the case, the payment row and the queue.
        jdbc.execute("""
            CREATE FUNCTION test_refuse_submitted() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN RAISE EXCEPTION 'refused for the test'; END; $$
            """);
        jdbc.execute("CREATE TRIGGER test_refuse_submitted BEFORE UPDATE ON deedpoll_citizen_application "
            + "FOR EACH ROW EXECUTE FUNCTION test_refuse_submitted()");
        try {
            assertThatThrownBy(() -> service.submit(new CitizenCaller(uid), draft))
                .isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.execute("DROP TRIGGER test_refuse_submitted ON deedpoll_citizen_application");
            jdbc.execute("DROP FUNCTION test_refuse_submitted()");
        }

        assertThat(cases()).isZero();
        assertThat(queueRows()).isZero();
        assertThat(stageStates(draft).values()).hasSize(2).containsOnly("Staged");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_ownedstage WHERE \"ownerId\" = ? "
            + "AND \"caseId\" IS NULL AND \"documentTypeId\" IS NULL", Integer.class, draft.toString())).isEqualTo(2);
    }

    @Test
    @DisplayName("a second draft refused PAYMENT_ALREADY_USED keeps its files Staged and queues none")
    void refusedSubmitKeepsFilesStaged() throws Exception {
        UUID first = createDraft(completeAnswers());
        pay(first, "stand-in-e004");
        submit(first, 201);
        UUID second = createDraft(completeAnswers());
        pay(second, "stand-in-e004");

        submit(second, 409);

        assertThat(queueRows()).isEqualTo(1);
        assertThat(stageStates(second).values()).hasSize(1).containsOnly("Staged");
    }

    @Test
    @DisplayName("an own-name draft with no supporting document is 400 on that field, before payment is asked about")
    void ownNameNeedsSupportingDocuments() throws Exception {
        UUID draft = createDraftWithoutEvidence(completeAnswers());

        // No payment is recorded: a 400 rather than a 402 shows the gate was never reached.
        String body = submit(draft, 400);

        assertThat(errorFields(body)).containsExactly("ajuploadsupporting_multiupload_1");
        assertThat(cases()).isZero();
    }

    @Test
    @DisplayName("a removed file does not count: a draft whose only file was removed is refused")
    void removedFileDoesNotCount() throws Exception {
        UUID draft = createDraftWithoutEvidence(completeAnswers());
        String only = holdFile(draft, EvidenceField.SUPPORTING_DOCUMENTS);
        jdbc.update("UPDATE deedpoll_ownedstage SET state = 'Removed' WHERE id = ?", only);
        jdbc.update("DELETE FROM deedpoll_stagedpayload WHERE id = ?", only);
        pay(draft, "stand-in-e005");

        assertThat(errorFields(submit(draft, 400))).containsExactly("ajuploadsupporting_multiupload_1");
    }

    @Test
    @DisplayName("an own-name draft needs only its supporting documents; no consent letter is asked for")
    void ownNameNeedsOnlyOneField() throws Exception {
        UUID draft = createDraftWithoutEvidence(completeAnswers());
        holdFile(draft, EvidenceField.SUPPORTING_DOCUMENTS);
        pay(draft, "stand-in-e006");

        submit(draft, 201);

        assertThat(queueRows()).isEqualTo(1);
    }

    @Test
    @DisplayName("the on-behalf branch needs both fields: either alone is 400 naming the other")
    void onBehalfNeedsBothFields() throws Exception {
        UUID supportingOnly = createDraftWithoutEvidence(onBehalf());
        holdFile(supportingOnly, EvidenceField.SUPPORTING_DOCUMENTS);
        pay(supportingOnly, "stand-in-e007");
        assertThat(errorFields(submit(supportingOnly, 400)))
            .containsExactly("consentlettertolodgeonbehalfofanadult_multiupload_1");

        UUID consentOnly = createDraftWithoutEvidence(onBehalf());
        holdFile(consentOnly, EvidenceField.CONSENT_LETTER);
        pay(consentOnly, "stand-in-e008");
        assertThat(errorFields(submit(consentOnly, 400))).containsExactly("ajuploadsupporting_multiupload_1");

        UUID neither = createDraftWithoutEvidence(onBehalf());
        assertThat(errorFields(submit(neither, 400))).containsExactlyInAnyOrder("ajuploadsupporting_multiupload_1",
            "consentlettertolodgeonbehalfofanadult_multiupload_1");
        assertThat(cases()).isZero();

        signIn("citizen-" + UUID.randomUUID());
        UUID both = createDraft(onBehalf());
        pay(both, "stand-in-e009");
        submit(both, 201);
        assertThat(queueRows()).isEqualTo(2);
    }

    @Test
    @DisplayName("the legal representative branch needs only its supporting documents")
    void legalRepresentativeNeedsOnlyOneField() throws Exception {
        ObjectNode answers = onBehalf();
        answers.put("ajyourself_radios_1", "No, I am a legal representative changing a client's name");
        UUID draft = createDraftWithoutEvidence(answers);
        holdFile(draft, EvidenceField.SUPPORTING_DOCUMENTS);
        pay(draft, "stand-in-e010");

        submit(draft, 201);
    }

    // --- The minor route (plan 20261214-citizen-minor-journey, decision 7) ---

    private List<String> queuedTypes(UUID draft) {
        return jdbc.queryForList("SELECT \"documentTypeId\" FROM deedpoll_ownedstage WHERE \"ownerKind\" = 'DRAFT' "
            + "AND \"ownerId\" = ? AND state = 'Queued'", String.class, draft.toString());
    }

    @ParameterizedTest(name = "aged {0}")
    @ValueSource(ints = {16, 17})
    @DisplayName("a minor aged 16 or 17 needs the minor's consent letter, filed under its own type")
    void minorAged16Or17NeedsTheLetter(int years) throws Exception {
        LocalDate born = today().minusYears(years).minusMonths(1);
        UUID without = createDraftWithoutEvidence(completeMinorAnswers(born));
        holdFile(without, EvidenceField.SUPPORTING_DOCUMENTS);
        pay(without, "stand-in-m" + years + "a");
        assertThat(errorFields(submit(without, 400))).containsExactly("minorsconsentletter_multiupload_1");
        assertThat(cases()).isZero();

        UUID with = createDraft(completeMinorAnswers(born));
        pay(with, "stand-in-m" + years + "b");
        submit(with, 201);
        assertThat(queuedTypes(with)).containsExactlyInAnyOrder(SUPPORTING_TYPE, MINOR_LETTER_TYPE);
        assertThat(EvidenceField.MINOR_CONSENT_LETTER.documentTypeId()).isEqualTo(MINOR_LETTER_TYPE);
    }

    @Test
    @DisplayName("a minor is never asked for the adult consent letter; one under 16 needs only supporting documents")
    void minorNeverNeedsTheAdultLetter() throws Exception {
        UUID sixteen = createDraftWithoutEvidence(completeMinorAnswers(today().minusYears(16).minusMonths(1)));
        assertThat(errorFields(submit(sixteen, 400))).containsExactlyInAnyOrder("ajuploadsupporting_multiupload_1",
            "minorsconsentletter_multiupload_1");

        UUID fifteen = createDraftWithoutEvidence(completeMinorAnswers(today().minusYears(15).minusMonths(6)));
        assertThat(errorFields(submit(fifteen, 400))).containsExactly("ajuploadsupporting_multiupload_1");
        assertThat(cases()).isZero();

        holdFile(fifteen, EvidenceField.SUPPORTING_DOCUMENTS);
        pay(fifteen, "stand-in-m15");
        submit(fifteen, 201);
        assertThat(queuedTypes(fifteen)).containsExactly(SUPPORTING_TYPE);
    }

    @Test
    @DisplayName("a minor's letter held by a 15-year-old's draft is queued with the rest, though not required")
    void unrequiredMinorLetterIsStillQueued() throws Exception {
        UUID draft = createDraft(completeMinorAnswers(today().minusYears(15)));
        holdFile(draft, EvidenceField.MINOR_CONSENT_LETTER);
        pay(draft, "stand-in-m15b");

        submit(draft, 201);

        assertThat(queuedTypes(draft)).containsExactlyInAnyOrder(SUPPORTING_TYPE, MINOR_LETTER_TYPE);
    }

    // --- The court-consideration evidence (plan 20261217-citizen-court-consideration, decision 5) ---

    @Test
    @DisplayName("a reason ticked with no evidence for it still submits: that field is never required")
    void courtConsiderationEvidenceIsNeverRequired() throws Exception {
        UUID adult = createDraft(considering(completeAnswers(), "Synthetic details.", "NonPublication"));
        pay(adult, "stand-in-cc1");
        submit(adult, 201);
        assertThat(queuedTypes(adult)).containsExactly(SUPPORTING_TYPE);

        UUID minor = createDraft(considering(completeMinorAnswers(today().minusYears(10)), "Synthetic details.",
            "DomesticAbuse"));
        pay(minor, "stand-in-cc2");
        submit(minor, 201);
        assertThat(queuedTypes(minor)).containsExactly(SUPPORTING_TYPE);
    }

    @Test
    @DisplayName("court-consideration evidence is queued under its own type, on either route, even beside None")
    void courtConsiderationEvidenceIsQueuedUnderItsType() throws Exception {
        UUID adult = createDraft(considering(completeAnswers(), "Synthetic details.", "Other"));
        holdFile(adult, EvidenceField.COURT_CONSIDERATION);
        pay(adult, "stand-in-cc3");
        submit(adult, 201);
        assertThat(queuedTypes(adult)).containsExactlyInAnyOrder(SUPPORTING_TYPE, COURT_TYPE);

        UUID minor = createDraft(considering(completeMinorAnswers(today().minusYears(10)), null, "None"));
        holdFile(minor, EvidenceField.COURT_CONSIDERATION);
        pay(minor, "stand-in-cc4");
        submit(minor, 201);
        assertThat(queuedTypes(minor)).containsExactlyInAnyOrder(SUPPORTING_TYPE, COURT_TYPE);
        assertThat(EvidenceField.COURT_CONSIDERATION.documentTypeId()).isEqualTo(COURT_TYPE);
    }
}
