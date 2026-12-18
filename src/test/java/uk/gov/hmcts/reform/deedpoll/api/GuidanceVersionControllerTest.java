package uk.gov.hmcts.reform.deedpoll.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A guide's versions, read and restored as its draft (plan 20261218-guidance-editing, decisions 5 and 9), through the
 * full security context and PostgreSQL.
 *
 * <p>Every test runs in a transaction that is rolled back, for {@link GuidanceEditControllerTest}'s reason: versions
 * are append-only, and a committed publish would change every other test's seeded version 1.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class GuidanceVersionControllerTest extends AbstractPostgresContainerTest {

    private static final String BASE = "/caseworker/guidance";
    private static final String SLUG = "how-a-case-moves-along";
    private static final String GUIDE = BASE + "/" + SLUG;
    private static final String DRAFT = GUIDE + "/draft";
    private static final String VERSIONS = GUIDE + "/versions";
    private static final String RESTORE_1 = VERSIONS + "/1/restore";
    private static final String EDITOR_NAME = "An editor";
    private static final String TEAM_LEADER = "caseworker-deedpoll-team-leader";
    private static final String DELIVERY_MANAGER = "caseworker-deedpoll-delivery-manager";
    private static final String STALE =
        "This draft has changed since you opened it. Reload the guide before saving.";
    private static final StubIdam IDAM = new StubIdam();

    static {
        IDAM.start();
    }

    @AfterAll
    static void stopIdam() {
        IDAM.stop();
    }

    @DynamicPropertySource
    static void idamProperties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;

    @BeforeEach
    void setUp() {
        IDAM.stubDefaults();
        as(TEAM_LEADER);
    }

    @Test
    @DisplayName("no token is 401 on every version route")
    void unauthenticated() throws Exception {
        mvc.perform(get(VERSIONS)).andExpect(status().isUnauthorized());
        mvc.perform(get(VERSIONS + "/1")).andExpect(status().isUnauthorized());
        mvc.perform(post(RESTORE_1).contentType(MediaType.APPLICATION_JSON).content("{\"revision\":null}"))
            .andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"caseworker-deedpoll", "caseworker-deedpoll-admin", "caseworker-deedpoll-judicial",
        "caseworker-civil"})
    @DisplayName("every version route refuses a caller without EDIT_GUIDANCE, forged bodies included")
    void refusedWithoutTheCapability(String role) throws Exception {
        as(role);

        perform(get(VERSIONS)).andExpect(status().isForbidden());
        perform(get(VERSIONS + "/1")).andExpect(status().isForbidden());
        perform(get(BASE + "/no-such-guide/versions")).andExpect(status().isForbidden());
        send(post(RESTORE_1), "{\"revision\":null}").andExpect(status().isForbidden());
        send(post(RESTORE_1), "{\"revision\":\"x\",\"forged\":true}").andExpect(status().isForbidden());
        send(post(VERSIONS + "/99/restore"), "{}").andExpect(status().isForbidden());

        assertThat(drafts()).isZero();
        assertThat(audit()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {TEAM_LEADER, DELIVERY_MANAGER})
    @DisplayName("version 1 is the original guidance: listed alone, with no publisher, and read whole")
    void theSeededVersion(String role) throws Exception {
        as(role);
        JsonNode published = body(perform(get(GUIDE)).andExpect(status().isOk()));

        JsonNode versions = body(perform(get(VERSIONS)).andExpect(status().isOk())).get("versions");
        JsonNode version = body(perform(get(VERSIONS + "/1")).andExpect(status().isOk()));

        assertThat(versions).hasSize(1);
        assertThat(versions.get(0).get("version").asInt()).isOne();
        assertThat(versions.get(0).get("publishedAt").isNull()).isTrue();
        assertThat(versions.get(0).get("publishedByName").isNull()).isTrue();
        assertThat(versions.get(0).get("restoredFrom").isNull()).isTrue();
        assertThat(version.get("slug").asText()).isEqualTo(SLUG);
        assertThat(version.get("version").asInt()).isOne();
        assertThat(version.get("title")).isEqualTo(published.get("title"));
        assertThat(version.get("summary")).isEqualTo(published.get("summary"));
        assertThat(version.get("blocks")).isEqualTo(published.get("blocks"));
        assertThat(version.get("publishedByName").isNull()).isTrue();
        assertThat(version.get("restoredFrom").isNull()).isTrue();
    }

    @Test
    @DisplayName("an unknown slug or version is 404 on every version route, and writes nothing")
    void unknown() throws Exception {
        perform(get(BASE + "/no-such-guide/versions")).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("No such guide"));
        perform(get(BASE + "/no-such-guide/versions/1")).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("No such guide"));
        for (String version : List.of("2", "0", "abc", "1234567890")) {
            perform(get(VERSIONS + "/" + version)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("This guide has no such version"));
            send(post(VERSIONS + "/" + version + "/restore"), "{\"revision\":null}")
                .andExpect(status().isNotFound());
        }
        send(post(BASE + "/no-such-guide/versions/1/restore"), "{\"revision\":null}")
            .andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("No such guide"));

        assertThat(drafts()).isZero();
        assertThat(audit()).isEmpty();
    }

    @Test
    @DisplayName("restore with no draft starts one from the version, and readers see no change")
    void restoreWithNoDraft() throws Exception {
        JsonNode published = body(perform(get(GUIDE)).andExpect(status().isOk()));

        JsonNode draft = body(send(post(RESTORE_1), "{\"revision\":null}").andExpect(status().isOk()));

        assertThat(draft.get("revision").asInt()).isZero();
        assertThat(draft.get("restoredFrom").asInt()).isOne();
        assertThat(draft.get("blocks")).isEqualTo(published.get("blocks"));
        assertThat(draft.get("updatedByName").asText()).isEqualTo(EDITOR_NAME);
        assertThat(draft.toString()).doesNotContain(StubIdam.SUBJECT);
        assertThat(jdbc.queryForObject("SELECT restored_from FROM deedpoll_guide_draft WHERE slug = ?",
                                       Integer.class, SLUG)).isOne();
        assertReadersSee(published);
        assertThat(audit()).containsExactly("GUIDE_RESTORED|");
    }

    @Test
    @DisplayName("restore over a draft replaces its content at the next revision and records the changed fields")
    void restoreOverADraft() throws Exception {
        JsonNode published = body(perform(get(GUIDE)).andExpect(status().isOk()));
        JsonNode started = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        ObjectNode change = saveBody(started).put("title", "A changed title");
        ((ArrayNode) change.get("blocks")).addObject().put("kind", "paragraph").put("text", "A new paragraph");
        send(put(DRAFT), change.toString()).andExpect(status().isOk());

        JsonNode draft = body(send(post(RESTORE_1), "{\"revision\":1}").andExpect(status().isOk()));

        assertThat(draft.get("revision").asInt()).isEqualTo(2);
        assertThat(draft.get("title")).isEqualTo(published.get("title"));
        assertThat(draft.get("blocks")).isEqualTo(published.get("blocks"));
        assertThat(draft.get("restoredFrom").asInt()).isOne();
        assertThat(jdbc.queryForObject("SELECT revision FROM deedpoll_guide_draft WHERE slug = ?", Integer.class,
                                       SLUG)).isEqualTo(2);
        assertReadersSee(published);
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|", "GUIDE_DRAFT_CHANGED|title,blocks",
                                            "GUIDE_RESTORED|title,blocks");
        assertNoTextAudited("A changed title", "A new paragraph");
    }

    @Test
    @DisplayName("a stale restore is 409, with or without a draft, and writes nothing")
    void staleRestore() throws Exception {
        send(post(RESTORE_1), "{\"revision\":0}").andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value(STALE));
        assertThat(drafts()).isZero();

        JsonNode started = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        send(put(DRAFT), saveBody(started).put("title", "A changed title").toString()).andExpect(status().isOk());

        send(post(RESTORE_1), "{\"revision\":null}").andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value(STALE));
        send(post(RESTORE_1), "{\"revision\":0}").andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value(STALE));
        send(post(RESTORE_1), "{\"revision\":2}").andExpect(status().isConflict());

        Map<String, Object> draft = jdbc.queryForMap(
            "SELECT revision, title, restored_from FROM deedpoll_guide_draft WHERE slug = ?", SLUG);
        assertThat(draft.get("revision")).isEqualTo(1);
        assertThat(draft.get("title")).isEqualTo("A changed title");
        assertThat(draft.get("restored_from")).isNull();
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|", "GUIDE_DRAFT_CHANGED|title");
    }

    @Test
    @DisplayName("a restore body other than revision alone, a whole number or null, is 400 on its key")
    void malformedRestore() throws Exception {
        send(post(RESTORE_1), "{}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("revision"));
        send(post(RESTORE_1), "{\"revision\":\"0\"}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("revision"));
        send(post(RESTORE_1), "{\"revision\":-1}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("revision"));
        send(post(RESTORE_1), "{\"revision\":null,\"title\":\"x\"}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("title"));

        assertThat(drafts()).isZero();
        assertThat(audit()).isEmpty();
    }

    @Test
    @DisplayName("restoredFrom is published with the next version, newest first, and only publish changes readers")
    void restoredFromIsPublished() throws Exception {
        JsonNode original = body(perform(get(GUIDE)).andExpect(status().isOk()));
        JsonNode started = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        send(put(DRAFT), saveBody(started).put("summary", "A changed summary").toString())
            .andExpect(status().isOk());
        send(post(DRAFT + "/publish"), "{\"revision\":1}").andExpect(status().isOk());
        JsonNode second = body(perform(get(GUIDE)).andExpect(status().isOk()));

        JsonNode restored = body(send(post(RESTORE_1), "{\"revision\":null}").andExpect(status().isOk()));
        assertThat(restored.get("summary")).isEqualTo(original.get("summary"));
        assertReadersSee(second);

        JsonNode third = body(send(post(DRAFT + "/publish"), "{\"revision\":2}").andExpect(status().isOk()));
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");

        assertThat(third.get("version").asInt()).isEqualTo(3);
        assertThat(third.get("summary")).isEqualTo(original.get("summary"));
        String text = perform(get(VERSIONS)).andExpect(status().isOk()).andReturn().getResponse()
            .getContentAsString();
        JsonNode versions = json.readTree(text).get("versions");
        assertThat(versions.findValues("version")).extracting(JsonNode::asInt).containsExactly(3, 2, 1);
        assertThat(versions.get(0).get("restoredFrom").asInt()).isOne();
        assertThat(versions.get(0).get("publishedByName").asText()).isEqualTo(EDITOR_NAME);
        assertThat(versions.get(0).get("publishedAt").isNull()).isFalse();
        assertThat(versions.get(1).get("restoredFrom").isNull()).isTrue();
        assertThat(versions.get(2).get("publishedByName").isNull()).isTrue();
        assertThat(text).doesNotContain(StubIdam.SUBJECT, "publishedById");
        JsonNode read = body(perform(get(VERSIONS + "/3")).andExpect(status().isOk()));
        assertThat(read.get("restoredFrom").asInt()).isOne();
        assertThat(read.get("publishedByName").asText()).isEqualTo(EDITOR_NAME);
        assertThat(read.get("blocks")).isEqualTo(original.get("blocks"));
        assertThat(audit()).endsWith("GUIDE_RESTORED|summary", "GUIDE_PUBLISHED|summary");
    }

    @Test
    @DisplayName("restoring the published version over a draft discards the draft's changes")
    void restoreThePublishedVersion() throws Exception {
        final JsonNode published = body(perform(get(GUIDE)).andExpect(status().isOk()));
        JsonNode started = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        send(put(DRAFT), saveBody(started).put("summary", "A changed summary").toString())
            .andExpect(status().isOk());

        send(post(RESTORE_1), "{\"revision\":1}").andExpect(status().isOk());

        send(post(DRAFT + "/publish"), "{\"revision\":2}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("The draft is the same as the published guide."));
        assertReadersSee(published);
    }

    private void assertReadersSee(JsonNode published) throws Exception {
        assertThat(body(perform(get(GUIDE)).andExpect(status().isOk()))).isEqualTo(published);
        as(Role.JUDICIAL.claimValue());
        JsonNode judicial = body(perform(get("/judicial/guidance/" + SLUG)).andExpect(status().isOk()));
        assertThat(judicial.get("version")).isEqualTo(published.get("version"));
        assertThat(judicial.get("summary")).isEqualTo(published.get("summary"));
        as(TEAM_LEADER);
    }

    /** A save body from a draft response: its revision and content, without what a body may not carry. */
    private ObjectNode saveBody(JsonNode draft) {
        ObjectNode body = json.createObjectNode();
        body.put("revision", draft.get("revision").asInt());
        body.set("title", draft.get("title"));
        body.set("summary", draft.get("summary"));
        ArrayNode blocks = body.putArray("blocks");
        for (JsonNode block : draft.get("blocks")) {
            ObjectNode copy = block.deepCopy();
            copy.remove("availability");
            blocks.add(copy);
        }
        return body;
    }

    private int drafts() {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide_draft", Integer.class);
    }

    /** This guide's audit entries, as action|fields; every test's rows are rolled back. */
    private List<String> audit() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT action, array_to_string(fields, ',') AS fields, actor_id, case_id, detail::text AS detail
              FROM deedpoll_audit_event
             WHERE entity_type = 'Guide' AND entity_id = ?
             ORDER BY id
            """, SLUG);
        for (Map<String, Object> row : rows) {
            assertThat(row.get("actor_id")).isEqualTo(StubIdam.SUBJECT);
            assertThat(row.get("case_id")).isNull();
            assertThat(row.get("detail")).isNull();
        }
        return rows.stream().map(row -> row.get("action") + "|" + row.get("fields")).toList();
    }

    private void assertNoTextAudited(String... texts) {
        String events = jdbc.queryForObject(
            "SELECT coalesce(string_agg(concat_ws('|', action, fields::text, detail::text), ';'), '')"
                + " FROM deedpoll_audit_event WHERE entity_type = 'Guide'", String.class);
        String values = jdbc.queryForObject(
            "SELECT coalesce(string_agg(concat_ws('|', v.old_value, v.new_value), ';'), '')"
                + " FROM deedpoll_audit_event_value v JOIN deedpoll_audit_event e ON e.id = v.event_id"
                + " WHERE e.entity_type = 'Guide'", String.class);
        assertThat(events + values).doesNotContain(texts);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private void as(String role) {
        IDAM.stubUserInfo(StubIdam.SUBJECT, EDITOR_NAME, List.of(role));
    }

    private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + IDAM.accessToken()));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
        return perform(request.contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
