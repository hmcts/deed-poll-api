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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The guidance editors' routes (plan 20261218-guidance-editing, decisions 5, 8, 9 and 11): the library, and a guide's
 * draft started, saved, discarded and published, through the full security context and PostgreSQL.
 *
 * <p><strong>Every test runs in a transaction that is rolled back.</strong> The container is shared by the whole
 * JVM and versions are append-only, so a committed publish would change what every other test reads as the seeded
 * version 1. MockMvc runs on the test's thread, so each request's transaction joins the test's; the publish test asks
 * Postgres to check the deferred constraints before the rollback.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class GuidanceEditControllerTest extends AbstractPostgresContainerTest {

    private static final String BASE = "/caseworker/guidance";
    private static final String LIBRARY = BASE + "/library";
    private static final String SLUG = "how-a-case-moves-along";
    private static final String DRAFT = BASE + "/" + SLUG + "/draft";
    private static final String PUBLISH = DRAFT + "/publish";
    private static final String RESTORE_1 = BASE + "/" + SLUG + "/versions/1/restore";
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
    @DisplayName("no token is 401 on every edit route")
    void unauthenticated() throws Exception {
        mvc.perform(get(LIBRARY)).andExpect(status().isUnauthorized());
        mvc.perform(post(DRAFT)).andExpect(status().isUnauthorized());
        mvc.perform(put(DRAFT).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isUnauthorized());
        mvc.perform(delete(DRAFT).param("revision", "0")).andExpect(status().isUnauthorized());
        mvc.perform(post(PUBLISH).contentType(MediaType.APPLICATION_JSON).content("{}"))
            .andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"caseworker-deedpoll", "caseworker-deedpoll-admin", "caseworker-deedpoll-judicial",
        "caseworker-civil"})
    @DisplayName("every edit route refuses a caller without EDIT_GUIDANCE, forged bodies included, and writes nothing")
    void refusedWithoutTheCapability(String role) throws Exception {
        insertDraft(2);
        final long events = guideEvents();
        as(role);

        perform(get(LIBRARY)).andExpect(status().isForbidden());
        perform(post(BASE + "/" + "checking-a-new-application" + "/draft")).andExpect(status().isForbidden());
        perform(post(DRAFT)).andExpect(status().isForbidden());
        send(put(DRAFT), "{\"revision\":2,\"title\":\"Forged\",\"forged\":true}").andExpect(status().isForbidden());
        perform(delete(DRAFT).param("revision", "2")).andExpect(status().isForbidden());
        perform(delete(DRAFT)).andExpect(status().isForbidden());
        send(post(PUBLISH), "{\"revision\":2,\"forged\":true}").andExpect(status().isForbidden());
        send(post(PUBLISH), "{}").andExpect(status().isForbidden());

        assertThat(jdbc.queryForObject("SELECT revision FROM deedpoll_guide_draft WHERE slug = ?", Integer.class,
                                       SLUG)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide_draft", Integer.class)).isOne();
        assertThat(publishedVersion()).isOne();
        assertThat(guideEvents()).isEqualTo(events);
    }

    @ParameterizedTest
    @ValueSource(strings = {"caseworker-deedpoll", "caseworker-deedpoll-judicial", "caseworker-civil"})
    @DisplayName("without EDIT_GUIDANCE a body that is not JSON, or of another type, is still 403: the check is first")
    void refusedBeforeTheBodyIsRead(String role) throws Exception {
        insertDraft(2);
        final long events = guideEvents();
        as(role);

        for (String path : List.of(DRAFT, PUBLISH, RESTORE_1)) {
            MockHttpServletRequestBuilder method = DRAFT.equals(path) ? put(path) : post(path);
            send(method, "{").andExpect(status().isForbidden());
            perform((DRAFT.equals(path) ? put(path) : post(path)).contentType(MediaType.TEXT_PLAIN).content("x"))
                .andExpect(status().isForbidden());
            perform((DRAFT.equals(path) ? put(path) : post(path))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).content("revision=2"))
                .andExpect(status().isForbidden());
            perform(DRAFT.equals(path) ? put(path) : post(path)).andExpect(status().isForbidden());
        }

        assertThat(jdbc.queryForObject("SELECT revision FROM deedpoll_guide_draft WHERE slug = ?", Integer.class,
                                       SLUG)).isEqualTo(2);
        assertThat(guideEvents()).isEqualTo(events);
    }

    @Test
    @DisplayName("an editor's unreadable body is 400, another media type 415, one over the cap 413; nothing written")
    void editorsBodyIsReadAfterTheCheck() throws Exception {
        insertDraft(2);
        final long events = guideEvents();
        as(TEAM_LEADER);

        send(put(DRAFT), "{").andExpect(status().isBadRequest());
        perform(put(DRAFT).contentType(MediaType.TEXT_PLAIN).content("x"))
            .andExpect(status().isUnsupportedMediaType());
        perform(post(PUBLISH).contentType(MediaType.APPLICATION_FORM_URLENCODED).content("revision=2"))
            .andExpect(status().isUnsupportedMediaType());
        String oversized = "{\"revision\":2,\"title\":\"" + "a".repeat(1024 * 1024) + "\"}";
        send(put(DRAFT), oversized).andExpect(status().isPayloadTooLarge());
        perform(post(PUBLISH)).andExpect(status().isBadRequest());

        assertThat(jdbc.queryForObject("SELECT revision FROM deedpoll_guide_draft WHERE slug = ?", Integer.class,
                                       SLUG)).isEqualTo(2);
        assertThat(publishedVersion()).isOne();
        assertThat(guideEvents()).isEqualTo(events);
    }

    @ParameterizedTest
    @ValueSource(strings = {TEAM_LEADER, DELIVERY_MANAGER})
    @DisplayName("a Team leader and a Delivery Manager start a draft: a copy of the published version at revision 0")
    void startsADraft(String role) throws Exception {
        as(role);
        JsonNode published = body(perform(get(BASE + "/" + SLUG)).andExpect(status().isOk()));

        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));

        assertThat(draft.get("slug").asText()).isEqualTo(SLUG);
        assertThat(draft.get("revision").asInt()).isZero();
        assertThat(draft.get("title")).isEqualTo(published.get("title"));
        assertThat(draft.get("summary")).isEqualTo(published.get("summary"));
        assertThat(draft.get("blocks")).isEqualTo(published.get("blocks"));
        assertThat(draft.get("restoredFrom").isNull()).isTrue();
        assertThat(draft.get("updatedByName").asText()).isEqualTo(EDITOR_NAME);
        assertThat(draft.toString()).doesNotContain(StubIdam.SUBJECT);
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|");
    }

    @Test
    @DisplayName("a draft started after a discard never reuses a revision, so an old request is 409")
    void recreatedDraftHasANewRevision() throws Exception {
        JsonNode first = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        assertThat(first.get("revision").asInt()).isZero();
        perform(delete(DRAFT).param("revision", "0")).andExpect(status().isNoContent());

        JsonNode second = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        assertThat(second.get("revision").asInt()).isEqualTo(1);
        send(put(DRAFT), saveBody(first).put("title", "An old editor's title").toString())
            .andExpect(status().isConflict());
        perform(delete(DRAFT).param("revision", "0")).andExpect(status().isConflict());
    }

    @Test
    @DisplayName("starting a second draft is 409, and an unknown slug is 404")
    void startTwice() throws Exception {
        perform(post(DRAFT)).andExpect(status().isCreated());

        perform(post(DRAFT)).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value("This guide already has a draft. Open it from the library."));
        perform(post(BASE + "/no-such-guide/draft")).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("No such guide"));
        perform(post(BASE + "/library/draft")).andExpect(status().isNotFound());
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|");
    }

    @Test
    @DisplayName("a save replaces the draft, moves its revision, keeps kept ids and records the changed fields only")
    void savesTheDraft() throws Exception {
        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        ObjectNode change = saveBody(draft);
        change.put("title", "A changed title");
        ArrayNode blocks = (ArrayNode) change.get("blocks");
        JsonNode first = blocks.get(0);
        blocks.remove(0);
        blocks.add(first);
        blocks.addObject().put("kind", "paragraph").put("text", "A new paragraph");

        JsonNode saved = body(send(put(DRAFT), change.toString()).andExpect(status().isOk()));

        assertThat(saved.get("revision").asInt()).isOne();
        assertThat(saved.get("title").asText()).isEqualTo("A changed title");
        JsonNode savedBlocks = saved.get("blocks");
        assertThat(savedBlocks.get(savedBlocks.size() - 2).get("id")).isEqualTo(first.get("id"));
        assertThat(savedBlocks.get(savedBlocks.size() - 1).get("id").asText())
            .isNotBlank().isNotEqualTo(first.get("id").asText());
        assertThat(jdbc.queryForObject("SELECT revision FROM deedpoll_guide_draft WHERE slug = ?", Integer.class,
                                       SLUG)).isOne();
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|", "GUIDE_DRAFT_CHANGED|title,blocks");
        assertNoTextAudited("A changed title", "A new paragraph");
    }

    @Test
    @DisplayName("a save of what the draft already says is unchanged: the same revision and no audit entry")
    void noOpSave() throws Exception {
        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));

        JsonNode saved = body(send(put(DRAFT), saveBody(draft).toString()).andExpect(status().isOk()));

        assertThat(saved).isEqualTo(draft);
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|");
    }

    @Test
    @DisplayName("a stale revision is 409 on save, publish and discard, before the no-op check, and writes nothing")
    void staleRevision() throws Exception {
        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        ObjectNode change = saveBody(draft);
        change.put("title", "A changed title");
        send(put(DRAFT), change.toString()).andExpect(status().isOk());

        ObjectNode sameAsDraftButStale = saveBody(draft);
        sameAsDraftButStale.put("title", "A changed title");
        send(put(DRAFT), sameAsDraftButStale.toString()).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value(STALE));
        ObjectNode invalidAndStale = saveBody(draft);
        invalidAndStale.put("title", "");
        send(put(DRAFT), invalidAndStale.toString()).andExpect(status().isConflict());
        send(post(PUBLISH), "{\"revision\":0}").andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value(STALE));
        perform(delete(DRAFT).param("revision", "0")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.error").value(STALE));
        send(put(DRAFT), saveBody(draft).put("revision", 7).put("title", "A changed title").toString())
            .andExpect(status().isConflict());

        assertThat(jdbc.queryForObject("SELECT revision FROM deedpoll_guide_draft WHERE slug = ?", Integer.class,
                                       SLUG)).isOne();
        assertThat(publishedVersion()).isOne();
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|", "GUIDE_DRAFT_CHANGED|title");
    }

    @Test
    @DisplayName("a body the rules refuse is 400 on each offending path, without its text, and saves nothing")
    void refusedBody() throws Exception {
        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        ObjectNode change = saveBody(draft);
        change.put("title", "Write to someone@example.com");
        ((ObjectNode) change.get("blocks").get(0)).put("availability", "aat-only");
        change.put("unexpected", true);

        String refusal = send(put(DRAFT), change.toString()).andExpect(status().isBadRequest())
            .andReturn().getResponse().getContentAsString();

        JsonNode errors = json.readTree(refusal).get("errors");
        assertThat(errors.findValuesAsText("field"))
            .containsExactlyInAnyOrder("unexpected", "title", "blocks[0].availability");
        assertThat(refusal).doesNotContain("someone@example.com");
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|");
    }

    @Test
    @DisplayName("a missing or malformed revision is 400 on revision, on save, publish and discard")
    void malformedRevision() throws Exception {
        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        ObjectNode noRevision = saveBody(draft);
        noRevision.remove("revision");

        send(put(DRAFT), noRevision.toString()).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("revision"));
        send(put(DRAFT), saveBody(draft).put("revision", "0").toString()).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("revision"));
        send(post(PUBLISH), "{}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("revision"));
        send(post(PUBLISH), "{\"revision\":0,\"title\":\"x\"}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("title"));
        perform(delete(DRAFT)).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("revision"));
        perform(delete(DRAFT).param("revision", "-1")).andExpect(status().isBadRequest());
        perform(delete(DRAFT).param("revision", "one")).andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide_draft", Integer.class)).isOne();
    }

    @Test
    @DisplayName("save, publish and discard with no draft are 404, and so is an unknown slug")
    void noDraft() throws Exception {
        JsonNode published = body(perform(get(BASE + "/" + SLUG)).andExpect(status().isOk()));
        ObjectNode body = json.createObjectNode().put("revision", 0).put("title", "A title")
            .put("summary", "A summary");
        body.putArray("blocks").addObject().put("kind", "paragraph").put("text", "Some text");

        send(put(DRAFT), body.toString()).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("This guide has no draft"));
        send(post(PUBLISH), "{\"revision\":0}").andExpect(status().isNotFound());
        perform(delete(DRAFT).param("revision", "0")).andExpect(status().isNotFound());
        send(put(BASE + "/no-such-guide/draft"), body.toString()).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.error").value("No such guide"));
        send(post(BASE + "/no-such-guide/draft/publish"), "{\"revision\":0}").andExpect(status().isNotFound());
        perform(delete(BASE + "/no-such-guide/draft").param("revision", "0")).andExpect(status().isNotFound());

        assertThat(body(perform(get(BASE + "/" + SLUG)))).isEqualTo(published);
        assertThat(audit()).isEmpty();
    }

    @Test
    @DisplayName("discard deletes the draft, leaves the published version alone, and is audited once with no fields")
    void discards() throws Exception {
        JsonNode published = body(perform(get(BASE + "/" + SLUG)).andExpect(status().isOk()));
        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        send(put(DRAFT), saveBody(draft).put("title", "A changed title").toString()).andExpect(status().isOk());

        perform(delete(DRAFT).param("revision", "1")).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide_draft", Integer.class)).isZero();
        assertThat(body(perform(get(BASE + "/" + SLUG)))).isEqualTo(published);
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|", "GUIDE_DRAFT_CHANGED|title",
                                            "GUIDE_DRAFT_DISCARDED|");
        perform(post(DRAFT)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("publish makes version 2, deletes the draft, and readers on both areas then see it")
    void publishes() throws Exception {
        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        send(put(DRAFT), saveBody(draft).put("summary", "A changed summary").toString()).andExpect(status().isOk());

        JsonNode published = body(send(post(PUBLISH), "{\"revision\":1}").andExpect(status().isOk()));
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");

        assertThat(published.get("version").asInt()).isEqualTo(2);
        assertThat(published.get("summary").asText()).isEqualTo("A changed summary");
        assertThat(published.get("publishedAt").isNull()).isFalse();
        assertThat(published.get("blocks")).isEqualTo(draft.get("blocks"));
        assertThat(published.toString()).doesNotContain(StubIdam.SUBJECT, EDITOR_NAME);
        assertThat(publishedVersion()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide_draft", Integer.class)).isZero();
        Map<String, Object> version = jdbc.queryForMap(
            "SELECT published_by_id, published_by_name, restored_from FROM deedpoll_guide_version"
                + " WHERE slug = ? AND version = 2", SLUG);
        assertThat(version.get("published_by_id")).isEqualTo(StubIdam.SUBJECT);
        assertThat(version.get("published_by_name")).isEqualTo(EDITOR_NAME);
        assertThat(version.get("restored_from")).isNull();
        for (String area : List.of(BASE, "/judicial/guidance")) {
            as(area.equals(BASE) ? Role.CASEWORKER.claimValue() : Role.JUDICIAL.claimValue());
            JsonNode read = body(perform(get(area + "/" + SLUG)).andExpect(status().isOk()));
            assertThat(read.get("version").asInt()).isEqualTo(2);
            assertThat(read.get("summary").asText()).isEqualTo("A changed summary");
        }
        as(TEAM_LEADER);
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|", "GUIDE_DRAFT_CHANGED|summary",
                                            "GUIDE_PUBLISHED|summary");
        assertNoTextAudited("A changed summary");

        JsonNode second = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        assertThat(second.get("summary").asText()).isEqualTo("A changed summary");
    }

    @Test
    @DisplayName("publishing a draft that says what the published version says is 400, and changes nothing")
    void publishUnchanged() throws Exception {
        perform(post(DRAFT)).andExpect(status().isCreated());

        send(post(PUBLISH), "{\"revision\":0}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("The draft is the same as the published guide."));

        assertThat(publishedVersion()).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide_draft", Integer.class)).isOne();
        assertThat(audit()).containsExactly("GUIDE_DRAFT_STARTED|");
    }

    @Test
    @DisplayName("a draft whose blocks differ from the published only by their ids is still the same")
    void publishUnchangedButForIds() throws Exception {
        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        ObjectNode renewed = saveBody(draft);
        for (JsonNode block : renewed.get("blocks")) {
            ((ObjectNode) block).remove("id");
        }
        JsonNode saved = body(send(put(DRAFT), renewed.toString()).andExpect(status().isOk()));
        assertThat(saved.get("revision").asInt()).isOne();

        send(post(PUBLISH), "{\"revision\":1}").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.error").value("The draft is the same as the published guide."));
    }

    @Test
    @DisplayName("the library is every guide's published version with its draft or null, by name and never subject")
    void library() throws Exception {
        JsonNode draft = body(perform(post(DRAFT)).andExpect(status().isCreated()));
        send(put(DRAFT), saveBody(draft).put("title", "A changed title").toString()).andExpect(status().isOk());
        as(DELIVERY_MANAGER);

        String text = perform(get(LIBRARY)).andExpect(status().isOk()).andReturn().getResponse()
            .getContentAsString();

        JsonNode guides = json.readTree(text).get("guides");
        assertThat(guides).hasSize(20);
        for (JsonNode guide : guides) {
            assertThat(guide.get("version").asInt()).isOne();
            assertThat(guide.get("blocks").size()).isPositive();
            if (guide.get("slug").asText().equals(SLUG)) {
                JsonNode shown = guide.get("draft");
                assertThat(guide.get("title").asText()).isEqualTo(draft.get("title").asText());
                assertThat(shown.get("title").asText()).isEqualTo("A changed title");
                assertThat(shown.get("revision").asInt()).isOne();
                assertThat(shown.get("updatedByName").asText()).isEqualTo(EDITOR_NAME);
                assertThat(shown.get("updatedAt").isNull()).isFalse();
                assertThat(shown.get("blocks")).isEqualTo(draft.get("blocks"));
            } else {
                assertThat(guide.get("draft").isNull()).as(guide.get("slug").asText()).isTrue();
            }
        }
        assertThat(text).doesNotContain(StubIdam.SUBJECT, "updatedById", "publishedById");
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

    private void insertDraft(int revision) {
        jdbc.update("""
            INSERT INTO deedpoll_guide_draft (slug, title, summary, blocks, revision, updated_at, updated_by_id,
                updated_by_name)
            SELECT slug, title, summary, blocks, ?, now(), 'subject-of-an-editor', 'An editor'
              FROM deedpoll_guide_version WHERE slug = ? AND version = 1
            """, revision, SLUG);
    }

    private int publishedVersion() {
        return jdbc.queryForObject("SELECT published_version FROM deedpoll_guide WHERE slug = ?", Integer.class,
                                   SLUG);
    }

    private long guideEvents() {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event WHERE entity_type = 'Guide'",
                                   Long.class);
    }

    /**
     * This guide's audit entries, as action|fields, each checked for the editor's attribution. Every test's rows are
     * rolled back, so the ones visible are this test's.
     */
    private List<String> audit() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT action, array_to_string(fields, ',') AS fields, actor_id, actor_name, case_id, detail::text AS detail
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
