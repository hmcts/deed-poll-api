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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenSubmitService;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPaymentGate;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPayments;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A citizen's submit with the stand-in payment gate, through the full chain and PostgreSQL. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenSubmitControllerTest extends CitizenSubmitTestBase {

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
    @Autowired
    private CitizenApplicationRepository drafts;
    @Autowired
    private PlatformTransactionManager transactions;

    @BeforeEach
    void clean() {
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

    @Test
    @DisplayName("a complete paid draft becomes one case in the normal queue, with its payment evidence")
    void happyPath() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0001");

        String body = submit(draft, 201);
        String reference = JsonPath.read(body, "$.reference");

        assertThat(reference).startsWith("KBDP");
        assertThat(cases()).isEqualTo(1);
        var row = jdbc.queryForMap("SELECT \"displayReference\", \"state\"::text AS state, "
            + "\"postCounter\"::text AS pc, \"createdBy\", \"applicantEmail\" FROM deedpoll_deedpoll");
        assertThat(row).containsEntry("displayReference", reference);
        assertThat(row).containsEntry("pc", "Online");
        assertThat(row).containsEntry("createdBy", "Citizen");
        var evidence = jdbc.queryForMap("SELECT * FROM deedpoll_citizen_submission");
        assertThat(evidence).containsEntry("payment_reference", "stand-in-0001");
        assertThat(evidence).containsEntry("payment_amount_pence", (long) StandInPaymentGate.STAND_IN_FEE_PENCE);
        assertThat(evidence).containsEntry("payment_stand_in", true);
        assertThat(evidence).containsEntry("origin", "Online");
        assertThat(evidence).containsEntry("reference", reference);
        // The stand-in has no GOV.UK Pay id, so its recorded reference is the case's Fee reference.
        assertThat(feeReference()).isEqualTo("stand-in-0001");
        assertThat((String) JsonPath.read(caseDetailAsStaff(), "$.feeReference")).isEqualTo("stand-in-0001");

        // The draft is hidden from the citizen once submitted, and no longer counts towards their drafts.
        mvc.perform(as(get(PATH + "/" + draft))).andExpect(status().isNotFound());
        mvc.perform(as(get(PATH))).andExpect(jsonPath("$.length()").value(0));
        assertThat(jdbc.queryForObject("SELECT deed_poll_id IS NOT NULL AND submitted_at IS NOT NULL "
            + "FROM deedpoll_citizen_application WHERE id = ?", Boolean.class, draft)).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"No, I am a legal representative changing a client's name",
        "No, I am completing this form on behalf of someone else, who is unable to complete the form"})
    @DisplayName("a represented paid draft becomes a case holding the representative's details")
    void represented(String branch) throws Exception {
        ObjectNode answers = completeAnswers();
        answers.put("ajyourself_radios_1", branch);
        answers.put("legalrepresentative_text_1", "Priya Shah");
        answers.put("legalrepresentative_email_1", "p.shah@example.com");
        ObjectNode address = answers.putObject("legalrepresentative_address_1");
        address.put("address_line_one", "1 Chambers Lane");
        address.put("address_line_two", "Temple");
        address.put("city", "London");
        address.put("postcode", "EC4A 1AA");
        address.put("country", "England");
        UUID draft = createDraft(answers);
        pay(draft, "stand-in-0011");

        submit(draft, 201);

        assertThat(cases()).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT \"representativeName\" AS name, \"representativeEmail\" AS email, "
            + "\"representativeAddress1\" AS a1, \"representativeAddress2\" AS a2, "
            + "\"representativeTownCity\" AS town, \"representativePostcode\" AS postcode, "
            + "\"applicantEmail\" AS applicant FROM deedpoll_deedpoll"))
            .containsEntry("name", "Priya Shah").containsEntry("email", "p.shah@example.com")
            .containsEntry("a1", "1 Chambers Lane").containsEntry("a2", "Temple").containsEntry("town", "London")
            .containsEntry("postcode", "EC4A 1AA").containsEntry("applicant", "a.okonkwo@example.com");
    }

    @Test
    @DisplayName("a parent's paid draft for a minor becomes a Minor case holding the minor and the parent")
    void minor() throws Exception {
        LocalDate born = today().minusYears(10).minusMonths(3);
        UUID draft = createDraft(completeMinorAnswers(born));
        pay(draft, "stand-in-0020");

        submit(draft, 201);

        assertThat(cases()).isEqualTo(1);
        String detail = caseDetailAsStaff();
        assertThat((String) JsonPath.read(detail, "$.type")).isEqualTo("Minor");
        assertThat((String) JsonPath.read(detail, "$.newForename")).isEqualTo("Sam");
        assertThat((String) JsonPath.read(detail, "$.newSurname")).isEqualTo("Smith");
        assertThat((String) JsonPath.read(detail, "$.oldForename")).isEqualTo("Samuel");
        assertThat((String) JsonPath.read(detail, "$.oldSurname")).isEqualTo("Brown");
        assertThat((String) JsonPath.read(detail, "$.parents")).isEqualTo("Jane Smith");
        assertThat((Integer) JsonPath.read(detail, "$.ageOfMinor")).isEqualTo(10);
        assertThat((String) JsonPath.read(detail, "$.minorDateOfBirth")).startsWith(born.toString());
        assertThat((String) JsonPath.read(detail, "$.applicantAddress1")).isEqualTo("3 Elm Street");
        assertThat((String) JsonPath.read(detail, "$.applicantPostcode")).isEqualTo("YO1 7HH");
        assertThat((String) JsonPath.read(detail, "$.applicantEmail")).isEqualTo("j.smith@example.com");
        // The confirmation is queued for the case, and goes to its applicant email: the submitting parent's.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_confirmation WHERE deed_poll_id = ?",
            Integer.class, caseId())).isEqualTo(1);
    }

    @Test
    @DisplayName("a married minor's and an 18-year-old's paid drafts are 400s naming their field, creating nothing")
    void minorRefusals() throws Exception {
        ObjectNode married = completeMinorAnswers(today().minusYears(12));
        married.put("minorsmaritalstatus_radios_1", "Yes");
        ObjectNode adult = completeMinorAnswers(today().minusYears(18).minusMonths(1));
        for (var refused : List.of(
            new Object[] {married, "minorsmaritalstatus_radios_1"},
            new Object[] {adult, "minorsdateofbirthandstatus_date_1"})) {
            signIn("citizen-" + UUID.randomUUID());
            UUID draft = createDraft((ObjectNode) refused[0]);
            pay(draft, "stand-in-" + UUID.randomUUID());

            String body = submit(draft, 400);

            assertThat(JsonPath.<List<String>>read(body, "$.errors[*].field")).as((String) refused[1])
                .containsExactly((String) refused[1]);
            assertThat(body).doesNotContain("Smith").doesNotContain("example.com");
        }
        assertThat(cases()).isZero();
        assertThat(submissions()).isZero();
    }

    @Test
    @DisplayName("a declaration saved as the single string web stores for one ticked box is submitted")
    void declarationAsASingleString() throws Exception {
        ObjectNode answers = completeAnswers();
        answers.put("ajconsent_checkboxes_1", "By ticking this box, I declare that all the information "
            + "provided is true and documents provided are genuine");
        UUID draft = createDraft(answers);
        pay(draft, "stand-in-0010");

        String reference = JsonPath.read(submit(draft, 201), "$.reference");

        assertThat(reference).startsWith("KBDP");
        assertThat(cases()).isEqualTo(1);
    }

    @Test
    @DisplayName("a second submit of the same draft answers 200 with the same reference and creates nothing")
    void replay() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0002");
        String first = JsonPath.read(submit(draft, 201), "$.reference");

        String second = JsonPath.read(submit(draft, 200), "$.reference");

        assertThat(second).isEqualTo(first);
        assertThat(cases()).isEqualTo(1);
        assertThat(submissions()).isEqualTo(1);
        assertThat(feeReference()).isEqualTo("stand-in-0002");
    }

    @Test
    @DisplayName("a replay still works after the submitted draft has expired and been cleaned up")
    void replayAcrossExpiry() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0003");
        String first = JsonPath.read(submit(draft, 201), "$.reference");

        jdbc.update("UPDATE deedpoll_citizen_application SET expires_at = now() - interval '1 day'");
        List<UUID> deleted = new TransactionTemplate(transactions).execute(status -> drafts.deleteExpired(10));
        assertThat(deleted).containsExactly(draft);

        assertThat((String) JsonPath.read(submit(draft, 200), "$.reference")).isEqualTo(first);
        assertThat(cases()).isEqualTo(1);
    }

    @Test
    @DisplayName("no payment is 402 and writes nothing")
    void noPayment() throws Exception {
        UUID draft = createDraft(completeAnswers());

        submit(draft, 402);

        assertThat(cases()).isZero();
        assertThat(submissions()).isZero();
    }

    @Test
    @DisplayName("a payment recorded for another citizen's draft is not this one's")
    void anotherCitizensPayment() throws Exception {
        UUID draft = createDraft(completeAnswers());
        payments.recordPayment("someone-else", draft, new StandInPayments.Recorded("stand-in-0004", true,
            StandInPaymentGate.STAND_IN_FEE_PENCE, "GBP", Instant.now()));

        submit(draft, 402);

        assertThat(cases()).isZero();
    }

    @Test
    @DisplayName("each missing required answer is a 400 naming its field, before payment is asked about")
    void incompleteIsRefusedBeforePayment() throws Exception {
        for (String field : List.of("ajnewname_text_1", "ajnewname_text_3", "ajoldname_text_1", "ajoldname_text_3",
            "applicantsaddress_address_1", "ajcurrentstatus_radios_1", "ajnationality_radios_1",
            "ajconsent_checkboxes_1", "submittersemailaddress_email_1", "contacttelephonenumber_number_1")) {
            ObjectNode answers = completeAnswers();
            answers.remove(field);
            // A citizen holds at most three open drafts, so each case is another citizen's.
            signIn("citizen-" + UUID.randomUUID());
            UUID draft = createDraft(answers);
            // No payment is recorded: a 400 rather than a 402 shows the gate was never reached.
            String body = submit(draft, 400);
            assertThat(JsonPath.<List<String>>read(body, "$.errors[*].field")).as(field).contains(field);
            assertThat(body).doesNotContain("Okonkwo").doesNotContain("example.com");
        }
        assertThat(cases()).isZero();
    }

    @Test
    @DisplayName("an unusable correspondence email is a 400 naming the field and never echoing the address")
    void badEmail() throws Exception {
        ObjectNode answers = completeAnswers();
        answers.put("submittersemailaddress_email_1", "not-an-address");
        UUID draft = createDraft(answers);

        String body = submit(draft, 400);

        assertThat(JsonPath.<List<String>>read(body, "$.errors[*].field")).contains("submittersemailaddress_email_1");
        assertThat(body).doesNotContain("not-an-address");
    }

    @Test
    @DisplayName("another citizen's draft and an unknown draft are the same 404")
    void notTheirs() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0005");
        signIn("citizen-" + UUID.randomUUID());

        String theirs = submit(draft, 404);
        String unknown = submit(UUID.randomUUID(), 404);

        assertThat(theirs).isEqualTo(unknown);
        mvc.perform(as(post(PATH + "/not-a-uuid/submit"))).andExpect(status().isNotFound());
        assertThat(cases()).isZero();
    }

    @Test
    @DisplayName("a second draft presenting an already used payment is 409 PAYMENT_ALREADY_USED and rolls back whole")
    void paymentUsedTwice() throws Exception {
        UUID first = createDraft(completeAnswers());
        pay(first, "stand-in-0006");
        submit(first, 201);
        UUID second = createDraft(completeAnswers());
        pay(second, "stand-in-0006");
        int serialsBefore = jdbc.queryForObject("SELECT sum(\"lastSerial\") FROM deedpoll_referencecounter",
            Integer.class);

        mvc.perform(as(post(PATH + "/" + second + "/submit"))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PAYMENT_ALREADY_USED"));

        assertThat(cases()).isEqualTo(1);
        assertThat(submissions()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sum(\"lastSerial\") FROM deedpoll_referencecounter", Integer.class))
            .as("the serial was not consumed").isEqualTo(serialsBefore);
    }

    @Test
    @DisplayName("two simultaneous submits of one draft create one case")
    void concurrentSubmitsOfOneDraft() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0008");

        List<String> references = race(List.of(() -> reference(draft), () -> reference(draft),
            () -> reference(draft)));

        assertThat(references).hasSize(3).containsOnly(references.get(0));
        assertThat(cases()).isEqualTo(1);
        assertThat(submissions()).isEqualTo(1);
    }

    @Test
    @DisplayName("two drafts submitted at once with one payment create one case; the loser is PAYMENT_ALREADY_USED")
    void concurrentSubmitsOfOnePayment() throws Exception {
        UUID one = createDraft(completeAnswers());
        UUID two = createDraft(completeAnswers());
        pay(one, "stand-in-0009");
        payments.recordPayment(uid, two, new StandInPayments.Recorded("stand-in-0009", true,
            StandInPaymentGate.STAND_IN_FEE_PENCE, "GBP", Instant.now()));

        List<String> outcomes = race(List.of(() -> outcome(one), () -> outcome(two)));

        assertThat(outcomes).containsExactlyInAnyOrder("created", "PAYMENT_ALREADY_USED");
        assertThat(cases()).isEqualTo(1);
        assertThat(submissions()).isEqualTo(1);
    }

    private String reference(UUID draft) {
        return service.submit(new CitizenCaller(uid), draft).reference();
    }

    private String outcome(UUID draft) {
        try {
            service.submit(new CitizenCaller(uid), draft);
            return "created";
        } catch (CitizenDraftConflictError refused) {
            return refused.refusal().name();
        }
    }

    private static <T> List<T> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(task));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    // --- What the citizen asks the court to consider (plan 20261217-citizen-court-consideration) ---

    private static List<ObjectNode> bothRoutes() {
        return List.of(completeAnswers(), completeMinorAnswers(today().minusYears(10)));
    }

    @Test
    @DisplayName("ticked reasons reach the case in the fixed order with the details, on either route, shown to staff")
    void courtConsiderationReasons() throws Exception {
        for (ObjectNode route : bothRoutes()) {
            signIn("citizen-" + UUID.randomUUID());
            UUID draft = createDraft(considering(route, " Line one\r\nline two ", "Other", "NonPublication"));
            pay(draft, "stand-in-" + UUID.randomUUID());

            submit(draft, 201);

            assertThat(jdbc.queryForObject("SELECT array_to_string(\"citizenConsiderations\", ',') "
                + "FROM deedpoll_deedpoll WHERE id::text = ?", String.class, caseId()))
                .isEqualTo("NonPublication,Other");
            String detail = caseDetailAsStaff();
            assertThat(JsonPath.<List<String>>read(detail, "$.citizenConsiderations"))
                .containsExactly("NonPublication", "Other");
            assertThat((String) JsonPath.read(detail, "$.citizenConsiderationDetails"))
                .isEqualTo("Line one\r\nline two");
            assertThat(JsonPath.<List<String>>read(detail, "$.readOnlyFields"))
                .contains("citizenConsiderations", "citizenConsiderationDetails");
            // CASE_CREATED records them as any field's value, and nothing else is set from them.
            assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event_value v "
                + "JOIN deedpoll_audit_event e ON e.id = v.event_id WHERE e.action = 'CASE_CREATED' "
                + "AND e.case_id::text = ? AND v.field IN ('citizenConsiderations', 'citizenConsiderationDetails')",
                Integer.class, caseId())).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_referral WHERE \"deedPollId\"::text = ?",
                Integer.class, caseId())).isZero();
            clean();
        }
    }

    @Test
    @DisplayName("'No, there is nothing else' is stored as the empty list with no details, on either route")
    void courtConsiderationNone() throws Exception {
        for (ObjectNode route : bothRoutes()) {
            signIn("citizen-" + UUID.randomUUID());
            UUID draft = createDraft(considering(route, null, "None"));
            pay(draft, "stand-in-" + UUID.randomUUID());

            submit(draft, 201);

            assertThat(jdbc.queryForObject("SELECT cardinality(\"citizenConsiderations\") = 0 "
                + "AND \"citizenConsiderationDetails\" IS NULL FROM deedpoll_deedpoll", Boolean.class)).isTrue();
            String detail = caseDetailAsStaff();
            assertThat(JsonPath.<List<String>>read(detail, "$.citizenConsiderations")).isEmpty();
            assertThat((Object) JsonPath.read(detail, "$.citizenConsiderationDetails")).isNull();
            clean();
        }
    }

    @Test
    @DisplayName("a draft from before the question is asked submits, with both columns null")
    void courtConsiderationNeverAsked() throws Exception {
        UUID draft = createDraft(completeAnswers());
        pay(draft, "stand-in-0030");

        submit(draft, 201);

        assertThat(jdbc.queryForObject("SELECT \"citizenConsiderations\" IS NULL "
            + "AND \"citizenConsiderationDetails\" IS NULL FROM deedpoll_deedpoll", Boolean.class)).isTrue();
        String detail = caseDetailAsStaff();
        assertThat((Object) JsonPath.read(detail, "$.citizenConsiderations")).isNull();
        assertThat((Object) JsonPath.read(detail, "$.citizenConsiderationDetails")).isNull();
    }

    @Test
    @DisplayName("each court-consideration refusal is a 400 naming its field on either route, creating nothing")
    void courtConsiderationRefusals() throws Exception {
        for (ObjectNode route : bothRoutes()) {
            for (ConsiderationRefusal refusal : considerationRefusals(route)) {
                signIn("citizen-" + UUID.randomUUID());
                UUID draft = createDraft(refusal.answers());
                pay(draft, "stand-in-" + UUID.randomUUID());

                String body = submit(draft, 400);

                assertThat(JsonPath.<List<String>>read(body, "$.errors[*].field")).as(refusal.name())
                    .containsExactly(refusal.field());
                assertThat(body).doesNotContain("Synthetic", "ddddddddd", "Publish");
            }
        }
        assertThat(cases()).isZero();
        assertThat(submissions()).isZero();
    }
}
