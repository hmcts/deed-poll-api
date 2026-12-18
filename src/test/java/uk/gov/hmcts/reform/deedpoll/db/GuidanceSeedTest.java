package uk.gov.hmcts.reform.deedpoll.db;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code V70__staff_guidance.sql}: the seed is today's shipped guides, pinned in
 * {@code src/test/resources/guidance/shipped-guides.json}, and the tables refuse what they must.
 *
 * <p>Every test runs in a transaction that is rolled back: the version table refuses the {@code DELETE} any other
 * cleanup would need. A refused statement aborts the transaction, so a test asserting a refusal sends it last.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Transactional
class GuidanceSeedTest extends AbstractPostgresContainerTest {

    private static final UUID NAMESPACE_URL = UUID.fromString("6ba7b811-9dad-11d1-80b4-00c04fd430c8");

    private static final String SLUG = "how-a-case-moves-along";

    private static final String BLOCKS = "[{\"kind\": \"paragraph\", \"text\": \"Synthetic text.\"}]";

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private JdbcTemplate jdbc;

    private static JsonNode shipped() throws IOException {
        try (InputStream in = GuidanceSeedTest.class.getResourceAsStream("/guidance/shipped-guides.json")) {
            return JSON.readTree(in);
        }
    }

    private static String migration() throws IOException {
        try (InputStream in = GuidanceSeedTest.class.getResourceAsStream(
            "/db/migration/V70__staff_guidance.sql")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /**
     * RFC 4122 version 5, as Python's {@code uuid.uuid5}.
     */
    private static UUID uuid5(UUID namespace, String name) throws NoSuchAlgorithmException {
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(ByteBuffer.allocate(16).putLong(namespace.getMostSignificantBits())
                        .putLong(namespace.getLeastSignificantBits()).array());
        byte[] hash = sha1.digest(name.getBytes(StandardCharsets.UTF_8));
        hash[6] = (byte) ((hash[6] & 0x0f) | 0x50);
        hash[8] = (byte) ((hash[8] & 0x3f) | 0x80);
        ByteBuffer bytes = ByteBuffer.wrap(hash, 0, 16);
        return new UUID(bytes.getLong(), bytes.getLong());
    }

    private Map<String, Map<String, Object>> seededVersions() {
        Map<String, Map<String, Object>> bySlug = new HashMap<>();
        for (Map<String, Object> row : jdbc.queryForList("""
            SELECT v.slug, v.version, v.title, v.summary, v.blocks::text AS blocks, v.restored_from, v.published_at,
                   v.published_by_id, v.published_by_name, g.published_version
              FROM deedpoll_guide_version v JOIN deedpoll_guide g ON g.slug = v.slug
            """)) {
            bySlug.put((String) row.get("slug"), row);
        }
        return bySlug;
    }

    private void insertVersion(String slug, int version, String title, String summary, String blocks,
                               Integer restoredFrom, String byName) {
        jdbc.update("""
            INSERT INTO deedpoll_guide_version (slug, version, title, summary, blocks, restored_from, published_at,
                                                published_by_id, published_by_name)
            VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
            """, slug, version, title, summary, blocks, restoredFrom, byName == null ? null : LocalDateTime.now(),
                    byName == null ? null : "subject-1", byName);
    }

    private void insertDraft(String title, String summary, String blocks, int revision) {
        jdbc.update("""
            INSERT INTO deedpoll_guide_draft (slug, title, summary, blocks, revision, updated_at, updated_by_id,
                                              updated_by_name)
            VALUES (?, ?, ?, ?::jsonb, ?, now(), 'subject-1', 'A Team leader')
            """, SLUG, title, summary, blocks, revision);
    }

    @Test
    @DisplayName("the seed is the 20 shipped guides, ignoring block ids: version 1, published, with no author")
    void seedEqualsTheShippedGuides() throws IOException {
        JsonNode shipped = shipped();
        Map<String, Map<String, Object>> seeded = seededVersions();

        assertThat(shipped).hasSize(20);
        assertThat(seeded).hasSize(20);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide", Long.class)).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide_draft", Long.class)).isZero();
        for (JsonNode guide : shipped) {
            String slug = guide.get("slug").asText();
            Map<String, Object> row = seeded.get(slug);
            assertThat(row).as(slug).isNotNull();
            assertThat(row.get("version")).as(slug).isEqualTo(1);
            assertThat(row.get("published_version")).as(slug).isEqualTo(1);
            assertThat(row.get("title")).as(slug).isEqualTo(guide.get("title").asText());
            assertThat(row.get("summary")).as(slug).isEqualTo(guide.get("summary").asText());
            assertThat(row.get("restored_from")).as(slug).isNull();
            assertThat(row.get("published_at")).as(slug).isNull();
            assertThat(row.get("published_by_id")).as(slug).isNull();
            assertThat(row.get("published_by_name")).as(slug).isNull();

            ArrayNode blocks = (ArrayNode) JSON.readTree((String) row.get("blocks"));
            blocks.forEach(block -> ((ObjectNode) block).remove("id"));
            assertThat(blocks).as(slug).isEqualTo(guide.get("blocks"));
        }
    }

    @Test
    @DisplayName("every block id is the UUIDv5 of guide:<slug>:block:<index> in the URL namespace, and unique")
    void blockIdsAreFixedAndUnique() throws IOException, NoSuchAlgorithmException {
        List<String> all = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> entry : seededVersions().entrySet()) {
            JsonNode blocks = JSON.readTree((String) entry.getValue().get("blocks"));
            for (int index = 0; index < blocks.size(); index++) {
                String id = blocks.get(index).get("id").asText();
                assertThat(id).as(entry.getKey() + " block " + index)
                    .isEqualTo(uuid5(NAMESPACE_URL, "guide:" + entry.getKey() + ":block:" + index).toString());
                all.add(id);
            }
        }

        // Python's uuid.uuid5(uuid.NAMESPACE_URL, "guide:how-a-case-moves-along:block:0"), so this test's
        // derivation is itself pinned.
        assertThat(uuid5(NAMESPACE_URL, "guide:how-a-case-moves-along:block:0"))
            .hasToString("974589ae-8ae3-53ed-bf5d-ebfa26eae94d");
        assertThat(all).hasSize(97).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("running the seed again inserts nothing")
    void seedIsIdempotent() throws IOException {
        String sql = migration();
        String seed = sql.substring(sql.indexOf("-- BEGIN SEED"), sql.indexOf("-- END SEED"));
        final String before = jdbc.queryForObject("SELECT string_agg(blocks::text, '|' ORDER BY slug)"
                                                + " FROM deedpoll_guide_version", String.class);

        jdbc.execute(seed);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide", Long.class)).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide_version", Long.class)).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT string_agg(blocks::text, '|' ORDER BY slug)"
                                           + " FROM deedpoll_guide_version", String.class)).isEqualTo(before);
    }

    @Test
    @DisplayName("a later version with an author, restored from an earlier one, and a draft are accepted")
    void acceptsWellFormedRows() {
        insertVersion(SLUG, 2, "Title", "Summary", BLOCKS, null, "A Team leader");
        insertVersion(SLUG, 3, "Title\r\n", "Summary", BLOCKS, 1, "A Delivery Manager");
        insertDraft("x".repeat(150), "y".repeat(300), BLOCKS, 0);

        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_guide_version WHERE slug = ?", Long.class,
                                       SLUG)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT revision FROM deedpoll_guide_draft WHERE slug = ?", Integer.class,
                                       SLUG)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bad Slug", "trailing-", "-leading", "two--dashes", "under_score", ""})
    @DisplayName("a guide's slug must be lower-case words joined by single hyphens")
    void refusesABadSlug(String slug) {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO deedpoll_guide (slug, published_version) VALUES (?, 1)",
                                             slug)).hasMessageContaining("check");
    }

    @Test
    @DisplayName("a guide's published version must be at least 1")
    void refusesAPublishedVersionBelowOne() {
        assertThatThrownBy(() -> jdbc.update("UPDATE deedpoll_guide SET published_version = 0 WHERE slug = ?",
                                             SLUG)).hasMessageContaining("check");
    }

    @Test
    @DisplayName("a title of 150 characters counting CRLF once is accepted, and 151 is refused")
    void refusesATitleOverTheLimit() {
        insertVersion(SLUG, 2, "x".repeat(148) + "\r\n", "Summary", BLOCKS, null, "A Team leader");

        assertThatThrownBy(() -> insertVersion(SLUG, 3, "x".repeat(151), "Summary", BLOCKS, null, "A Team leader"))
            .hasMessageContaining("check");
    }

    @ParameterizedTest
    @ValueSource(strings = {"title", "summary"})
    @DisplayName("a blank title or summary is refused")
    void refusesBlankText(String field) {
        String title = "title".equals(field) ? "  \n" : "Title";
        String summary = "summary".equals(field) ? " " : "Summary";

        assertThatThrownBy(() -> insertVersion(SLUG, 2, title, summary, BLOCKS, null, "A Team leader"))
            .hasMessageContaining("check");
    }

    @Test
    @DisplayName("a summary over 300 characters is refused")
    void refusesASummaryOverTheLimit() {
        assertThatThrownBy(() -> insertVersion(SLUG, 2, "Title", "y".repeat(301), BLOCKS, null, "A Team leader"))
            .hasMessageContaining("check");
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "{\"kind\": \"paragraph\"}", "\"text\""})
    @DisplayName("blocks must be a non-empty array")
    void refusesBlocksThatAreNotANonEmptyArray(String blocks) {
        assertThatThrownBy(() -> insertVersion(SLUG, 2, "Title", "Summary", blocks, null, "A Team leader"))
            .hasMessageContaining("check");
    }

    @Test
    @DisplayName("more than 60 blocks are refused")
    void refusesTooManyBlocks() {
        String sixtyOne = "[" + String.join(", ", Collections.nCopies(61, "{}")) + "]";

        assertThatThrownBy(() -> insertVersion(SLUG, 2, "Title", "Summary", sixtyOne, null, "A Team leader"))
            .hasMessageContaining("check");
    }

    @Test
    @DisplayName("a later version without an author is refused")
    void refusesALaterVersionWithoutAnAuthor() {
        assertThatThrownBy(() -> insertVersion(SLUG, 2, "Title", "Summary", BLOCKS, null, null))
            .hasMessageContaining("check");
    }

    @Test
    @DisplayName("a version 1 with an author is refused")
    void refusesAnAuthoredVersionOne() {
        jdbc.update("INSERT INTO deedpoll_guide (slug, published_version) VALUES ('synthetic-guide', 1)");

        assertThatThrownBy(() -> insertVersion("synthetic-guide", 1, "Title", "Summary", BLOCKS, null,
                                               "A Team leader")).hasMessageContaining("check");
    }

    @Test
    @DisplayName("a version 0 is refused")
    void refusesVersionZero() {
        assertThatThrownBy(() -> insertVersion(SLUG, 0, "Title", "Summary", BLOCKS, null, null))
            .hasMessageContaining("check");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    @DisplayName("a version restored from itself, a later one or version 0 is refused")
    void refusesARestoredFromThatIsNotEarlier(int restoredFrom) {
        assertThatThrownBy(() -> insertVersion(SLUG, 2, "Title", "Summary", BLOCKS, restoredFrom, "A Team leader"))
            .hasMessageContaining("check");
    }

    @Test
    @DisplayName("a draft restored from a version that does not exist is refused")
    void refusesADraftRestoredFromAnUnknownVersion() {
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO deedpoll_guide_draft (slug, title, summary, blocks, restored_from, updated_at, updated_by_id,
                                              updated_by_name)
            VALUES (?, 'Title', 'Summary', ?::jsonb, 9, now(), 'subject-1', 'A Team leader')
            """, SLUG, BLOCKS)).hasMessageContaining("foreign key");
    }

    @Test
    @DisplayName("a draft with a negative revision is refused")
    void refusesANegativeRevision() {
        assertThatThrownBy(() -> insertDraft("Title", "Summary", BLOCKS, -1)).hasMessageContaining("check");
    }

    @Test
    @DisplayName("a draft over the title limit is refused")
    void refusesADraftOverTheTitleLimit() {
        assertThatThrownBy(() -> insertDraft("x".repeat(151), "Summary", BLOCKS, 0)).hasMessageContaining("check");
    }

    @Test
    @DisplayName("a draft with no author is refused")
    void refusesADraftWithoutAnAuthor() {
        assertThatThrownBy(() -> jdbc.update("""
            INSERT INTO deedpoll_guide_draft (slug, title, summary, blocks, updated_at, updated_by_id)
            VALUES (?, 'Title', 'Summary', ?::jsonb, now(), 'subject-1')
            """, SLUG, BLOCKS)).hasMessageContaining("null");
    }

    @Test
    @DisplayName("a second draft of one guide is refused")
    void refusesASecondDraft() {
        insertDraft("Title", "Summary", BLOCKS, 0);

        assertThatThrownBy(() -> insertDraft("Title", "Summary", BLOCKS, 0)).hasMessageContaining("duplicate");
    }

    @Test
    @DisplayName("a draft or version of an unknown guide is refused")
    void refusesAnUnknownGuide() {
        assertThatThrownBy(() -> insertVersion("no-such-guide", 2, "Title", "Summary", BLOCKS, null,
                                               "A Team leader")).hasMessageContaining("foreign key");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "UPDATE deedpoll_guide_version SET title = 'Rewritten' WHERE slug = 'how-a-case-moves-along'",
        "DELETE FROM deedpoll_guide_version WHERE slug = 'how-a-case-moves-along'",
        "TRUNCATE deedpoll_guide_version CASCADE",
    })
    @DisplayName("an UPDATE, DELETE or TRUNCATE of a version is refused")
    void refusesChangingAVersion(String statement) {
        assertThatThrownBy(() -> jdbc.execute(statement)).hasMessageContaining("append-only");
    }
}
