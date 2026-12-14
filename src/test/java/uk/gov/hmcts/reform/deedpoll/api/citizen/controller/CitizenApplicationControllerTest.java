package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import com.jayway.jsonpath.JsonPath;
import uk.gov.hmcts.reform.authorisation.filters.ServiceAuthFilter;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.auth.StubS2s;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The citizen's draft operations, through the full chain and PostgreSQL. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenApplicationControllerTest extends AbstractPostgresContainerTest {

    private static final String PATH = "/citizen/applications";
    private static final String WEB = "deed-poll-web-s2s-token";
    private static final String AUDIENCE = "deed-poll-web";
    private static final String FIRST = """
        {"answers":{"forename":"Ann","aliases":["a","b"],"address":{"line1":"1 High St"}},
         "progress":["name"]}
        """;

    private static final StubIdam IDAM = new StubIdam();
    private static final StubS2s S2S = new StubS2s();

    static {
        IDAM.start();
        S2S.start();
    }

    @AfterAll
    static void stop() {
        IDAM.stop();
        S2S.stop();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;

    private String uid;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        S2S.reset();
        S2S.token(WEB, "deed_poll_web");
        IDAM.stubDefaults();
        uid = "citizen-" + java.util.UUID.randomUUID();
        signIn(uid);
    }

    /** Userinfo answers this uid for every token until the next call. */
    private void signIn(String as) {
        IDAM.stubUserInfoBody("{\"sub\": \"%s\", \"uid\": \"%s\"}".formatted(StubIdam.SUBJECT, as));
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(ServiceAuthFilter.AUTHORISATION, "Bearer " + WEB);
        headers.setBearerAuth(IDAM.accessToken(
            c -> c.audience(AUDIENCE).jwtID(java.util.UUID.randomUUID().toString())));
        return request.headers(headers).contentType("application/json");
    }

    private String create(String body) throws Exception {
        MvcResult result = mvc.perform(as(post(PATH)).content(body)).andExpect(status().isCreated()).andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    @Test
    @DisplayName("creates a draft, lists it and reads it back with revision 1")
    void createListRead() throws Exception {
        String id = create(FIRST);

        mvc.perform(as(get(PATH))).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(id))
            .andExpect(jsonPath("$[0].updated_at").exists()).andExpect(jsonPath("$[0].expires_at").exists());
        mvc.perform(as(get(PATH + "/" + id))).andExpect(status().isOk())
            .andExpect(jsonPath("$.answers.forename").value("Ann"))
            .andExpect(jsonPath("$.answers.aliases[1]").value("b"))
            .andExpect(jsonPath("$.answers.address.line1").value("1 High St"))
            .andExpect(jsonPath("$.progress[0]").value("name"))
            .andExpect(jsonPath("$.citizenship").isEmpty())
            .andExpect(jsonPath("$.revision").value(1))
            .andExpect(jsonPath("$.expires_at").exists()).andExpect(jsonPath("$.created_at").exists())
            // deed-poll-web's client refuses a draft without updated_at, so the citizen sees "unavailable".
            .andExpect(jsonPath("$.updated_at").exists());
    }

    /**
     * deed-poll-web's client (libs/deed-poll-api-client, `draftSchema`) requires every one of these keys on a draft and
     * refuses a response missing any as invalid, which the citizen sees as "the service is unavailable". Until
     * 2026-12-11 `updated_at` was missing, so no first page could be saved in any environment.
     */
    private static final java.util.Set<String> DRAFT_KEYS = java.util.Set.of(
        "id", "answers", "progress", "citizenship", "revision", "created_at", "updated_at", "expires_at");

    private static java.util.Set<String> keysOf(MvcResult result) throws Exception {
        java.util.Map<String, Object> draft = JsonPath.read(result.getResponse().getContentAsString(), "$");
        return draft.keySet();
    }

    @Test
    @DisplayName("create, read and save each answer a draft with every key deed-poll-web requires")
    void draftCarriesEveryKeyWebRequires() throws Exception {
        MvcResult created = mvc.perform(as(post(PATH)).content(FIRST)).andExpect(status().isCreated()).andReturn();
        assertThat(keysOf(created)).as("create").containsExactlyInAnyOrderElementsOf(DRAFT_KEYS);
        String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");

        MvcResult read = mvc.perform(as(get(PATH + "/" + id))).andExpect(status().isOk()).andReturn();
        assertThat(keysOf(read)).as("read").containsExactlyInAnyOrderElementsOf(DRAFT_KEYS);

        MvcResult saved = mvc.perform(as(patch(PATH + "/" + id)).content("{\"revision\":1,\"answers\":{}}"))
            .andExpect(status().isOk()).andReturn();
        assertThat(keysOf(saved)).as("save").containsExactlyInAnyOrderElementsOf(DRAFT_KEYS);
    }

    @Test
    @DisplayName("a save replaces a field, removes one given null, bumps the revision and counts the save")
    void save() throws Exception {
        String id = create(FIRST);

        mvc.perform(as(patch(PATH + "/" + id)).content("""
            {"revision":1,"answers":{"forename":"Anna","aliases":null,"surname":"Lee"},
             "progress":["name","address"],"citizenship":{"country":"UK"}}"""))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.revision").value(2))
            .andExpect(jsonPath("$.answers.forename").value("Anna"))
            .andExpect(jsonPath("$.answers.surname").value("Lee"))
            .andExpect(jsonPath("$.answers.aliases").doesNotExist())
            .andExpect(jsonPath("$.answers.address.line1").value("1 High St"))
            .andExpect(jsonPath("$.progress.length()").value(2))
            .andExpect(jsonPath("$.citizenship.country").value("UK"));
        assertThat(jdbc.queryForObject("SELECT save_count FROM deedpoll_citizen_application", Integer.class))
            .isEqualTo(2);

        // Absent citizenship is kept; an explicit null clears it.
        mvc.perform(as(patch(PATH + "/" + id)).content("{\"revision\":2,\"answers\":{}}"))
            .andExpect(jsonPath("$.citizenship.country").value("UK"));
        mvc.perform(as(patch(PATH + "/" + id)).content("{\"revision\":3,\"citizenship\":null}"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.citizenship").isEmpty());
    }

    @Test
    @DisplayName("a stale revision is 409 STALE_REVISION and changes nothing")
    void staleRevision() throws Exception {
        String id = create(FIRST);

        mvc.perform(as(patch(PATH + "/" + id)).content("{\"revision\":7,\"answers\":{\"forename\":\"X\"}}"))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("STALE_REVISION"));
        mvc.perform(as(get(PATH + "/" + id))).andExpect(jsonPath("$.answers.forename").value("Ann"))
            .andExpect(jsonPath("$.revision").value(1));
    }

    @Test
    @DisplayName("deletes a draft with 204, and it is gone")
    void deleteDraft() throws Exception {
        String id = create(FIRST);

        mvc.perform(as(delete(PATH + "/" + id))).andExpect(status().isNoContent());
        mvc.perform(as(get(PATH + "/" + id))).andExpect(status().isNotFound());
        mvc.perform(as(delete(PATH + "/" + id))).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("a fourth open draft is 409 TOO_MANY_DRAFTS; a submitted one does not count, nor another citizen's")
    void tooManyDrafts() throws Exception {
        final String first = create(FIRST);
        create(FIRST);
        create(FIRST);

        mvc.perform(as(post(PATH)).content(FIRST)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("TOO_MANY_DRAFTS"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_application WHERE owner_uid = ?",
            Integer.class, uid)).isEqualTo(3);

        // A submitted application is no longer an open draft, so it frees its place.
        jdbc.update("UPDATE deedpoll_citizen_application SET submitted_at = now() WHERE id = ?::uuid", first);
        create(FIRST);
        mvc.perform(as(post(PATH)).content(FIRST)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("TOO_MANY_DRAFTS"));

        signIn("someone-else-" + uid);
        create(FIRST);
    }

    @Test
    @DisplayName("with staging off, the three document routes are 503 DOCUMENT_UPLOAD_UNAVAILABLE")
    void documentRoutesUnavailableWhileStagingIsOff() throws Exception {
        String id = create(FIRST);
        mvc.perform(as(get(PATH + "/" + id + "/documents"))).andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DOCUMENT_UPLOAD_UNAVAILABLE"));
        mvc.perform(as(delete(PATH + "/" + id + "/documents/" + java.util.UUID.randomUUID())))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DOCUMENT_UPLOAD_UNAVAILABLE"));
        var file = new org.springframework.mock.web.MockMultipartFile("file", "a.pdf", "application/pdf",
            "%PDF-1.4\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        mvc.perform(as(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .multipart(PATH + "/" + id + "/documents").file(file)
                .param("field", "ajuploadsupporting_multiupload_1"))
                .contentType(org.springframework.http.MediaType.MULTIPART_FORM_DATA)
                .header("Idempotency-Key", java.util.UUID.randomUUID().toString()))
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("DOCUMENT_UPLOAD_UNAVAILABLE"));
    }

    @Test
    @DisplayName("refuses a name, a value or a total outside the shape, naming the field and never the value")
    void shapeAndSize() throws Exception {
        mvc.perform(as(post(PATH)).content("{\"answers\":{\"Bad-Name\":\"x\"},\"progress\":[]}"))
            .andExpect(status().isBadRequest());
        MvcResult number = mvc.perform(as(post(PATH)).content("{\"answers\":{\"age\":12},\"progress\":[]}"))
            .andExpect(status().isBadRequest()).andReturn();
        assertThat(number.getResponse().getContentAsString()).contains("answers.age").doesNotContain("12");
        mvc.perform(as(post(PATH)).content("{\"answers\":{\"a\":[1]},\"progress\":[]}"))
            .andExpect(status().isBadRequest());
        mvc.perform(as(post(PATH)).content("{\"answers\":{\"a\":\"x\"}}")).andExpect(status().isBadRequest());
        mvc.perform(as(post(PATH)).content("{\"progress\":[]}")).andExpect(status().isBadRequest());

        String big = "x".repeat(40 * 1024);
        mvc.perform(as(post(PATH)).content("{\"answers\":{\"a\":\"%s\",\"b\":\"%s\"},\"progress\":[]}"
            .formatted(big, big))).andExpect(status().isBadRequest());

        // A save that takes the total over the cap is refused, though each page is small.
        String id = create("{\"answers\":{\"a\":\"%s\"},\"progress\":[]}".formatted(big));
        mvc.perform(as(patch(PATH + "/" + id)).content("{\"revision\":1,\"answers\":{\"b\":\"%s\"}}".formatted(big)))
            .andExpect(status().isBadRequest());
        mvc.perform(as(patch(PATH + "/" + id)).content("{\"answers\":{}}")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("another citizen's id, an expired draft and an unknown id answer the same 404")
    void sameNotFound() throws Exception {
        String mine = create(FIRST);
        String expired = create(FIRST);
        jdbc.update("UPDATE deedpoll_citizen_application SET expires_at = now() - interval '1 second' "
            + "WHERE id = ?::uuid", expired);

        signIn("intruder-" + uid);
        String stranger = mvc.perform(as(get(PATH + "/" + mine))).andExpect(status().isNotFound()).andReturn()
            .getResponse().getContentAsString();
        signIn(uid);
        String gone = mvc.perform(as(get(PATH + "/" + expired))).andExpect(status().isNotFound()).andReturn()
            .getResponse().getContentAsString();
        String unknown = mvc.perform(as(get(PATH + "/" + java.util.UUID.randomUUID())))
            .andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        String malformed = mvc.perform(as(get(PATH + "/not-an-id"))).andExpect(status().isNotFound()).andReturn()
            .getResponse().getContentAsString();
        assertThat(gone).isEqualTo(stranger);
        assertThat(unknown).isEqualTo(stranger);
        assertThat(malformed).isEqualTo(stranger);

        signIn("intruder-" + uid);
        mvc.perform(as(patch(PATH + "/" + mine)).content("{\"revision\":1,\"answers\":{}}"))
            .andExpect(status().isNotFound());
        mvc.perform(as(delete(PATH + "/" + mine))).andExpect(status().isNotFound());
        mvc.perform(as(get(PATH))).andExpect(jsonPath("$.length()").value(0));

        signIn(uid);
        mvc.perform(as(patch(PATH + "/" + expired)).content("{\"revision\":1,\"answers\":{}}"))
            .andExpect(status().isNotFound());
        mvc.perform(as(get(PATH))).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(as(get(PATH + "/" + mine))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("expiry follows the setting at each save; a later change moves no existing draft; 90 days is the cap")
    void retention() throws Exception {
        try {
            jdbc.update("UPDATE deedpoll_process_settings SET draft_retention_days = 10 WHERE id = 1");
            String id = create(FIRST);
            assertThat(days(id)).isBetween(9.99, 10.0);

            jdbc.update("UPDATE deedpoll_process_settings SET draft_retention_days = 60 WHERE id = 1");
            assertThat(days(id)).as("a later change moves nothing").isBetween(9.99, 10.0);

            mvc.perform(as(patch(PATH + "/" + id)).content("{\"revision\":1,\"answers\":{\"a\":\"b\"}}"))
                .andExpect(status().isOk());
            assertThat(days(id)).as("the next save reads the setting then").isBetween(59.99, 60.0);

            jdbc.update("UPDATE deedpoll_citizen_application SET created_at = now() - interval '50 days' "
                + "WHERE id = ?::uuid", id);
            mvc.perform(as(patch(PATH + "/" + id)).content("{\"revision\":2,\"answers\":{\"a\":\"c\"}}"))
                .andExpect(status().isOk());
            assertThat(days(id)).as("never past created_at + 90 days").isBetween(39.99, 40.0);
            jdbc.update("UPDATE deedpoll_process_settings SET draft_retention_days = 90 WHERE id = 1");
            for (int revision = 3; revision < 6; revision++) {
                mvc.perform(as(patch(PATH + "/" + id)).content(
                    "{\"revision\":" + revision + ",\"answers\":{\"a\":\"d\"}}")).andExpect(status().isOk());
            }
            assertThat(days(id)).as("the cap holds after many saves").isBetween(39.99, 40.0);
        } finally {
            jdbc.update("UPDATE deedpoll_process_settings SET draft_retention_days = 30 WHERE id = 1");
        }
    }

    private double days(String id) {
        return jdbc.queryForObject("SELECT extract(epoch FROM (expires_at - now())) / 86400 "
            + "FROM deedpoll_citizen_application WHERE id = ?::uuid", Double.class, id);
    }

    @Test
    @DisplayName("a create and a delete are audited under the citizen's uid with field names only; a save is not")
    void audited() throws Exception {
        jdbc.update("DELETE FROM deedpoll_audit_event_value WHERE event_id IN (SELECT id FROM deedpoll_audit_event "
            + "WHERE entity_type = 'CitizenApplication')");
        String id = create(FIRST);
        mvc.perform(as(patch(PATH + "/" + id)).content("{\"revision\":1,\"answers\":{\"surname\":\"Smith\"}}"))
            .andExpect(status().isOk());
        mvc.perform(as(delete(PATH + "/" + id))).andExpect(status().isNoContent());

        var events = jdbc.queryForList("SELECT action, actor_id, actor_name, fields::text AS fields, "
            + "coalesce(detail::text, '') AS detail, case_id FROM deedpoll_audit_event "
            + "WHERE entity_type = 'CitizenApplication' AND entity_id = ? ORDER BY id", id);

        assertThat(events).extracting(e -> e.get("action"))
            .containsExactly("CITIZEN_DRAFT_CREATED", "CITIZEN_DRAFT_DELETED");
        assertThat(events).allSatisfy(e -> {
            assertThat(e.get("actor_id")).isEqualTo(uid);
            assertThat(e.get("actor_name")).isEqualTo("Citizen");
            assertThat(e.get("case_id")).isNull();
            String everything = e.toString();
            assertThat(everything).doesNotContain("Ann", "High St", "Smith", "a, b");
        });
        assertThat((String) events.get(0).get("fields")).contains("forename", "aliases", "address");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event_value v JOIN deedpoll_audit_event e "
            + "ON e.id = v.event_id WHERE e.entity_id = ?", Integer.class, id)).isZero();
    }
}
