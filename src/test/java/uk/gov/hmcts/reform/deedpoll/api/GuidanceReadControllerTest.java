package uk.gov.hmcts.reform.deedpoll.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.test.web.servlet.ResultActions;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.config.StaffArea;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideReaders;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The four guidance reader routes (plan 20261218-guidance-editing, decision 3), through the full security context
 * and PostgreSQL: {@code /caseworker/guidance} for staff and {@code /judicial/guidance} for Masters, each serving
 * the published version and never a draft.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GuidanceReadControllerTest extends AbstractPostgresContainerTest {

    private static final String STAFF = "/caseworker/guidance";
    private static final String JUDICIAL = "/judicial/guidance";
    private static final List<String> AREAS = List.of(STAFF, JUDICIAL);
    private static final String SLUG = "how-a-case-moves-along";
    private static final String AAT_ONLY_SLUG = "checking-a-new-application";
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
        jdbc.update("DELETE FROM deedpoll_guide_draft");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM deedpoll_guide_draft");
    }

    @Test
    @DisplayName("no token is 401 on every reader route")
    void unauthenticated() throws Exception {
        for (String area : AREAS) {
            mvc.perform(get(area)).andExpect(status().isUnauthorized());
            mvc.perform(get(area + "/" + SLUG)).andExpect(status().isUnauthorized());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"caseworker-deedpoll", "caseworker-deedpoll-team-leader", "caseworker-deedpoll-admin",
        "caseworker-deedpoll-delivery-manager"})
    @DisplayName("every staff role reads the caseworker routes")
    void staffRead(String role) throws Exception {
        as(role);

        authorised(STAFF).andExpect(status().isOk()).andExpect(jsonPath("$.guides.length()").value(20));
        authorised(STAFF + "/" + SLUG).andExpect(status().isOk()).andExpect(jsonPath("$.slug").value(SLUG));
    }

    @ParameterizedTest
    @ValueSource(strings = {"caseworker-deedpoll", "caseworker-deedpoll-team-leader", "caseworker-deedpoll-admin",
        "caseworker-deedpoll-delivery-manager", "caseworker-civil"})
    @DisplayName("nobody but a Master reads the judicial routes")
    void staffRefusedJudicial(String role) throws Exception {
        as(role);

        authorised(JUDICIAL).andExpect(status().isForbidden());
        authorised(JUDICIAL + "/" + SLUG).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("a Master reads the judicial routes and is refused the caseworker ones")
    void judicialRead() throws Exception {
        as(Role.JUDICIAL.claimValue());

        authorised(JUDICIAL).andExpect(status().isOk()).andExpect(jsonPath("$.guides.length()").value(20));
        authorised(JUDICIAL + "/" + SLUG).andExpect(status().isOk()).andExpect(jsonPath("$.slug").value(SLUG));
        authorised(STAFF).andExpect(status().isForbidden());
        authorised(STAFF + "/" + SLUG).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("a role outside both areas is refused all four")
    void outsiderRefused() throws Exception {
        as("caseworker-civil");

        authorised(STAFF).andExpect(status().isForbidden());
        authorised(STAFF + "/" + SLUG).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("each area's readers are exactly the roles its StaffArea admits")
    void readersMatchTheAreas() {
        assertThat(claimValues(GuideReaders.STAFF)).containsExactlyInAnyOrder(StaffArea.CASEWORKER.authorities());
        assertThat(claimValues(GuideReaders.JUDICIAL)).containsExactlyInAnyOrder(StaffArea.JUDICIAL.authorities());
    }

    @Test
    @DisplayName("the list is every seeded guide's version 1, by slug, with no blocks and no attribution")
    void listIsThePublishedVersion() throws Exception {
        JsonNode shipped = shipped();
        List<String> slugs = new ArrayList<>();
        shipped.forEach(guide -> slugs.add(guide.get("slug").asText()));
        slugs.sort(null);

        for (String area : AREAS) {
            asReaderOf(area);
            JsonNode guides = body(authorised(area).andExpect(status().isOk())).get("guides");

            assertThat(guides).hasSize(20);
            List<String> listed = new ArrayList<>();
            guides.forEach(guide -> listed.add(guide.get("slug").asText()));
            assertThat(listed).containsExactlyElementsOf(slugs);
            for (JsonNode guide : guides) {
                JsonNode source = guideIn(shipped, guide.get("slug").asText());
                assertThat(guide.get("title").asText()).isEqualTo(source.get("title").asText());
                assertThat(guide.get("summary").asText()).isEqualTo(source.get("summary").asText());
                assertThat(guide.get("version").asInt()).isOne();
                assertThat(guide.get("publishedAt").isNull()).isTrue();
                assertThat(guide.has("blocks")).isFalse();
            }
            assertThat(guides.toString()).doesNotContain("publishedBy", "updatedBy", StubIdam.SUBJECT);
        }
    }

    @Test
    @DisplayName("one guide is its published content, blocks in order with their stored ids")
    void oneGuideIsThePublishedContent() throws Exception {
        JsonNode source = guideIn(shipped(), SLUG);
        JsonNode storedIds = json.readTree(jdbc.queryForObject(
            "SELECT jsonb_path_query_array(blocks, '$[*].id')::text FROM deedpoll_guide_version"
                + " WHERE slug = ? AND version = 1", String.class, SLUG));

        for (String area : AREAS) {
            asReaderOf(area);
            JsonNode guide = body(authorised(area + "/" + SLUG).andExpect(status().isOk()));

            assertThat(guide.get("title").asText()).isEqualTo(source.get("title").asText());
            assertThat(guide.get("summary").asText()).isEqualTo(source.get("summary").asText());
            assertThat(guide.get("version").asInt()).isOne();
            assertThat(guide.get("publishedAt").isNull()).isTrue();
            JsonNode blocks = guide.get("blocks");
            assertThat(blocks).hasSize(source.get("blocks").size());
            for (int i = 0; i < blocks.size(); i++) {
                ObjectNode served = blocks.get(i).deepCopy();
                assertThat(served.get("id").asText()).isEqualTo(storedIds.get(i).asText());
                served.remove("id");
                assertThat(served).as("block %d", i).isEqualTo(source.get("blocks").get(i));
            }
        }
    }

    @Test
    @DisplayName("AAT-only blocks are served with their mark, unfiltered")
    void aatOnlyBlocksAreServed() throws Exception {
        JsonNode source = guideIn(shipped(), AAT_ONLY_SLUG);

        for (String area : AREAS) {
            asReaderOf(area);
            JsonNode blocks = body(authorised(area + "/" + AAT_ONLY_SLUG).andExpect(status().isOk())).get("blocks");

            assertThat(blocks).hasSize(source.get("blocks").size());
            for (int i = 0; i < blocks.size(); i++) {
                assertThat(blocks.get(i).path("availability").asText(null))
                    .as("block %d", i).isEqualTo(source.get("blocks").get(i).path("availability").asText(null));
            }
            assertThat(blocks.get(0).get("availability").asText()).isEqualTo("aat-only");
        }
    }

    @Test
    @DisplayName("a draft is never served: both reads stay on the published version")
    void draftNeverServed() throws Exception {
        String blocks = jdbc.queryForObject(
            "SELECT blocks::text FROM deedpoll_guide_version WHERE slug = ? AND version = 1", String.class, SLUG);
        jdbc.update("""
            INSERT INTO deedpoll_guide_draft (slug, title, summary, blocks, revision, updated_at, updated_by_id,
                updated_by_name)
            VALUES (?, 'Draft title', 'Draft summary', ?::jsonb, 3, now(), 'subject-of-an-editor', 'An editor')
            """, SLUG, blocks);
        String published = guideIn(shipped(), SLUG).get("title").asText();

        for (String area : AREAS) {
            asReaderOf(area);
            String list = authorised(area).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            JsonNode guide = body(authorised(area + "/" + SLUG).andExpect(status().isOk()));

            assertThat(list).doesNotContain("Draft title", "Draft summary", "An editor", "subject-of-an-editor");
            assertThat(guide.get("title").asText()).isEqualTo(published);
            assertThat(guide.toString()).doesNotContain("Draft title", "Draft summary", "revision", "An editor");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-such-guide", "library-of-nothing", "HOW-A-CASE-MOVES-ALONG"})
    @DisplayName("an unknown slug is 404 on both areas")
    void unknownSlug(String slug) throws Exception {
        for (String area : AREAS) {
            asReaderOf(area);
            authorised(area + "/" + slug).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("No such guide"));
        }
    }

    private static List<String> claimValues(GuideReaders readers) {
        return Arrays.stream(readers.roles()).map(Role::claimValue).toList();
    }

    private JsonNode shipped() throws IOException {
        try (InputStream in = GuidanceReadControllerTest.class.getResourceAsStream("/guidance/shipped-guides.json")) {
            return json.readTree(in);
        }
    }

    private static JsonNode guideIn(JsonNode shipped, String slug) {
        for (JsonNode guide : shipped) {
            if (guide.get("slug").asText().equals(slug)) {
                return guide;
            }
        }
        throw new AssertionError("no shipped guide " + slug);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }

    private void asReaderOf(String area) {
        as(STAFF.equals(area) ? Role.CASEWORKER.claimValue() : Role.JUDICIAL.claimValue());
    }

    private void as(String role) {
        IDAM.stubUserInfo(StubIdam.SUBJECT, "Staff", List.of(role));
    }

    private ResultActions authorised(String path) throws Exception {
        return mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + IDAM.accessToken()));
    }
}
