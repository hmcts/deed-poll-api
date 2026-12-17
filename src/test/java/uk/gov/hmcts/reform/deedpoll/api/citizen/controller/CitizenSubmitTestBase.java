package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uk.gov.hmcts.reform.authorisation.filters.ServiceAuthFilter;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.auth.StubS2s;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenApplicationMapper;
import uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Shared setup for the citizen submit tests: stubs, a signed-in citizen and a complete draft. */
abstract class CitizenSubmitTestBase extends AbstractPostgresContainerTest {

    static final String PATH = "/citizen/applications";
    static final String WEB = "deed-poll-web-s2s-token";
    static final String AUDIENCE = "deed-poll-web";
    static final ObjectMapper JSON = new ObjectMapper();
    static final StubIdam IDAM = new StubIdam();
    static final StubS2s S2S = new StubS2s();
    static final String ON_BEHALF = "No, I am completing this form on behalf of someone else, who is unable to "
        + "complete the form";
    static final String MINOR_DECLARATION = "By ticking this box I/we hereby declare on behalf of the minor that "
        + "I/we agree to the above statements.";
    static final String DECLARATION = "By ticking this box, I declare that all the information provided is true "
        + "and documents provided are genuine";

    static {
        IDAM.start();
        S2S.start();
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;

    String uid;

    @BeforeEach
    void signInCitizen() {
        S2S.reset();
        S2S.token(WEB, "deed_poll_web");
        IDAM.stubDefaults();
        signIn("citizen-" + UUID.randomUUID());
    }

    void signIn(String as) {
        uid = as;
        IDAM.stubUserInfoBody("{\"sub\": \"%s\", \"uid\": \"%s\"}".formatted(StubIdam.SUBJECT, as));
    }

    MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(ServiceAuthFilter.AUTHORISATION, "Bearer " + WEB);
        headers.setBearerAuth(IDAM.accessToken(c -> c.audience(AUDIENCE).jwtID(UUID.randomUUID().toString())));
        return request.headers(headers).contentType("application/json");
    }

    /** The journey's answers for a complete adult application. */
    static ObjectNode completeAnswers() {
        ObjectNode node = JSON.createObjectNode();
        node.put("journeytype_radios_1", "Adult");
        node.put("ajyourself_radios_1", "Yes, I am changing my own name");
        node.put("ajnewname_text_1", "Alexandra");
        node.put("ajnewname_text_3", "Okonkwo");
        node.put("ajoldname_text_1", "Alexander");
        node.put("ajoldname_text_3", "Smith");
        ObjectNode address = node.putObject("applicantsaddress_address_1");
        address.put("address_line_one", "12 Cedar Road");
        address.put("city", "Leeds");
        address.put("postcode", "LS1 4AB");
        address.put("country", "England");
        node.put("ajcurrentstatus_radios_1", "Widowed");
        node.put("ajnationality_radios_1", "British citizen");
        node.putArray("ajconsent_checkboxes_1").add(DECLARATION);
        node.put("submittersemailaddress_email_1", "a.okonkwo@example.com");
        node.put("contacttelephonenumber_number_1", "+44 7700 900123");
        return node;
    }

    /** The journey's answers for a complete minor's application, made by one parent, with this date of birth. */
    static ObjectNode completeMinorAnswers(LocalDate dateOfBirth) {
        ObjectNode node = JSON.createObjectNode();
        node.put("journeytype_radios_1", "Minor");
        node.put("parentsdetails_text_5", "Jane");
        node.put("parentsdetails_text_4", "Smith");
        node.put("parentsdetails_text_2", "Mother");
        ObjectNode address = node.putObject("parentsdetails_address_1");
        address.put("address_line_one", "3 Elm Street");
        address.put("city", "York");
        address.put("postcode", "YO1 7HH");
        address.put("country", "England");
        node.put("parentsdetails_radios_1", "No");
        node.put("minorsnewname_text_1", "Sam");
        node.put("minorsnewname_text_3", "Smith");
        node.put("minorsoldname_text_1", "Samuel");
        node.put("minorsoldname_text_3", "Brown");
        node.put("minorsmaritalstatus_radios_1", "No");
        node.putObject("minorsdateofbirthandstatus_date_1")
            .put("day", Integer.toString(dateOfBirth.getDayOfMonth()))
            .put("month", Integer.toString(dateOfBirth.getMonthValue()))
            .put("year", Integer.toString(dateOfBirth.getYear()));
        node.put("ajnationality_radios_1", "British citizen");
        node.putArray("onbehalfofminordeclaration_checkboxes_1").add(MINOR_DECLARATION);
        node.putArray("ajconsent_checkboxes_1").add(DECLARATION);
        node.put("submittersemailaddress_email_1", "j.smith@example.com");
        node.put("contacttelephonenumber_number_1", "01904 000000");
        return node;
    }

    static final String CONSIDERATIONS = "courtconsideration_checkboxes_1";
    static final String CONSIDERATION_DETAILS = "courtconsideration_textarea_1";

    /** These answers with the court-consideration question answered by these ticks and, if not null, these details. */
    static ObjectNode considering(ObjectNode answers, String details, String... ticked) {
        ObjectNode with = answers.deepCopy();
        var list = with.putArray(CONSIDERATIONS);
        for (String tick : ticked) {
            list.add(tick);
        }
        if (details != null) {
            with.put(CONSIDERATION_DETAILS, details);
        }
        return with;
    }

    /** A court-consideration answer submit and payment start both refuse, and the field the refusal names. */
    record ConsiderationRefusal(String name, ObjectNode answers, String field) {
    }

    /** Each court-consideration refusal (plan 20261217-citizen-court-consideration, decision 2), on this route. */
    static List<ConsiderationRefusal> considerationRefusals(ObjectNode route) {
        ObjectNode detailsAlone = route.deepCopy();
        detailsAlone.put(CONSIDERATION_DETAILS, "Synthetic details");
        return List.of(
            new ConsiderationRefusal("empty", considering(route, null), CONSIDERATIONS),
            new ConsiderationRefusal("unknown code", considering(route, "Why", "Publish"), CONSIDERATIONS),
            new ConsiderationRefusal("ticked twice", considering(route, "Why", "Other", "Other"), CONSIDERATIONS),
            new ConsiderationRefusal("none with a reason", considering(route, null, "None", "Other"), CONSIDERATIONS),
            new ConsiderationRefusal("no details", considering(route, null, "DomesticAbuse"), CONSIDERATION_DETAILS),
            new ConsiderationRefusal("details too long", considering(route, "d".repeat(1001), "Other"),
                CONSIDERATION_DETAILS),
            new ConsiderationRefusal("details beside none", considering(route, "Why", "None"),
                CONSIDERATION_DETAILS),
            new ConsiderationRefusal("details without the question", detailsAlone, CONSIDERATION_DETAILS));
    }

    /** Today in London, the day a submit made now is received. */
    static LocalDate today() {
        return LocalDate.now(ZoneId.of("Europe/London"));
    }

    /** Whether these answers are a minor's aged 16 or 17 today, by the mapper's own age rule. */
    static boolean minorAged16Or17(ObjectNode answers) {
        return "Minor".equals(answers.path("journeytype_radios_1").asText(null))
            && CitizenApplicationMapper.minorAge(answers, today())
                .map(age -> age.age().getYears() >= 16).orElse(false);
    }

    /**
     * Creates a draft holding the evidence its route requires (plan 20261214-citizen-5a, decision 6): one supporting
     * document, a consent letter on the on-behalf branch, and the minor's consent letter for a minor aged 16 or 17.
     */
    UUID createDraft(ObjectNode answers) throws Exception {
        UUID draft = createDraftWithoutEvidence(answers);
        holdFile(draft, EvidenceField.SUPPORTING_DOCUMENTS);
        if (ON_BEHALF.equals(answers.path("ajyourself_radios_1").asText(null))) {
            holdFile(draft, EvidenceField.CONSENT_LETTER);
        }
        if (minorAged16Or17(answers)) {
            holdFile(draft, EvidenceField.MINOR_CONSENT_LETTER);
        }
        return draft;
    }

    /**
     * Stages one small file on the signed-in citizen's draft directly, as an admission would leave it: whatever the
     * staging switch says, because submit reads the stages and not the switch. Answers the stage's id.
     */
    String holdFile(UUID draft, EvidenceField field) {
        String id = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO deedpoll_stagedpayload (id, content, "sizeBytes", checksum)
            VALUES (?, decode('010203', 'hex'), 3, encode(sha256(decode('010203', 'hex')), 'hex'))
            """, id);
        jdbc.update("""
            INSERT INTO deedpoll_ownedstage
              (id, "ownerKind", "ownerId", subject, "operationId", "originalName", "mimeType", "sizeBytes",
               checksum, "createdOn", "expiresOn", state, field)
            VALUES (?, 'DRAFT', ?, ?, ?, 'synthetic.pdf', 'application/pdf', 3,
                    encode(sha256(decode('010203', 'hex')), 'hex'),
                    CURRENT_TIMESTAMP, CURRENT_TIMESTAMP + interval '90 days', 'Staged', ?)
            """, id, draft.toString(), uid, UUID.randomUUID(), field.wireName());
        return id;
    }

    /** A draft's stages' states, by stage id. */
    Map<String, String> stageStates(UUID draft) {
        Map<String, String> states = new TreeMap<>();
        jdbc.query("SELECT id, state FROM deedpoll_ownedstage WHERE \"ownerKind\" = 'DRAFT' AND \"ownerId\" = ?",
            row -> {
                states.put(row.getString(1), row.getString(2));
            }, draft.toString());
        return states;
    }

    UUID createDraftWithoutEvidence(ObjectNode answers) throws Exception {
        ObjectNode body = JSON.createObjectNode();
        body.set("answers", answers);
        body.putArray("progress");
        MvcResult result = mvc.perform(as(post(PATH)).content(body.toString()))
            .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.id"));
    }

    int cases() {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_deedpoll", Integer.class);
    }

    /** The one case's Fee reference, as stored. */
    String feeReference() {
        return jdbc.queryForObject("SELECT \"feeReference\" FROM deedpoll_deedpoll", String.class);
    }

    /** The one case's id. */
    String caseId() {
        return jdbc.queryForObject("SELECT id::text FROM deedpoll_deedpoll", String.class);
    }

    /** The one case's details as a caseworker reads them; the citizen is signed in again afterwards. */
    String caseDetailAsStaff() throws Exception {
        IDAM.stubUserInfo(StubIdam.SUBJECT, "A Caseworker", List.of("caseworker-deedpoll"));
        try {
            return mvc.perform(get("/caseworker/cases/" + caseId()).header(HttpHeaders.AUTHORIZATION,
                    "Bearer " + IDAM.accessToken()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        } finally {
            signIn(uid);
        }
    }

    int submissions() {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_submission", Integer.class);
    }
}
