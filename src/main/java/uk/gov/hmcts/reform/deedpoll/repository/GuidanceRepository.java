package uk.gov.hmcts.reform.deedpoll.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideBlock;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideContent;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideContentRules;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideDraft;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideSummary;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideVersion;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideVersionEntry;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.LibraryGuide;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.PublishedGuide;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * V70's guide, version and draft tables. Blocks travel as jsonb text, in their stored form
 * ({@code GuideBlock.toStored}).
 */
@Repository
public class GuidanceRepository {

    // Compile-time constants, one per variant, so no statement is assembled at runtime.
    private static final String LIST_PUBLISHED = """
        SELECT g.slug, v.version, v.title, v.summary, v.published_at
          FROM deedpoll_guide g
          JOIN deedpoll_guide_version v ON v.slug = g.slug AND v.version = g.published_version
         ORDER BY g.slug
        """;
    private static final String FIND_PUBLISHED = """
        SELECT g.slug, v.version, v.title, v.summary, v.blocks::text AS blocks, v.published_at
          FROM deedpoll_guide g
          JOIN deedpoll_guide_version v ON v.slug = g.slug AND v.version = g.published_version
         WHERE g.slug = ?
        """;

    private static final String LIBRARY = """
        SELECT g.slug, v.version, v.title, v.summary, v.blocks::text AS blocks, v.published_at,
               d.title AS draft_title, d.summary AS draft_summary, d.blocks::text AS draft_blocks, d.revision,
               d.restored_from, d.updated_at, d.updated_by_name
          FROM deedpoll_guide g
          JOIN deedpoll_guide_version v ON v.slug = g.slug AND v.version = g.published_version
          LEFT JOIN deedpoll_guide_draft d ON d.slug = g.slug
         ORDER BY g.slug
        """;
    private static final String LOCK_GUIDE = """
        SELECT published_version FROM deedpoll_guide WHERE slug = ? FOR UPDATE
        """;
    private static final String FIND_DRAFT_FOR_UPDATE = """
        SELECT slug, title AS draft_title, summary AS draft_summary, blocks::text AS draft_blocks, revision,
               restored_from, updated_at, updated_by_name
          FROM deedpoll_guide_draft
         WHERE slug = ?
           FOR UPDATE
        """;
    private static final String FIND_VERSION = """
        SELECT slug, version, title, summary, blocks::text AS blocks, published_at
          FROM deedpoll_guide_version
         WHERE slug = ? AND version = ?
        """;
    private static final String INSERT_DRAFT = """
        INSERT INTO deedpoll_guide_draft (slug, title, summary, blocks, revision, restored_from, updated_at,
            updated_by_id, updated_by_name)
        SELECT ?, ?, ?, ?::jsonb, g.draft_floor + 1, ?, ?, ?, ?
          FROM deedpoll_guide g
         WHERE g.slug = ?
        RETURNING revision
        """;
    private static final String UPDATE_DRAFT = """
        UPDATE deedpoll_guide_draft
           SET title = ?, summary = ?, blocks = ?::jsonb, revision = ?, updated_at = ?, updated_by_id = ?,
               updated_by_name = ?
         WHERE slug = ? AND revision = ?
        """;
    private static final String DELETE_DRAFT = """
        DELETE FROM deedpoll_guide_draft WHERE slug = ?
        """;
    private static final String RAISE_FLOOR = """
        UPDATE deedpoll_guide SET draft_floor = GREATEST(draft_floor, ?) WHERE slug = ?
        """;
    private static final String INSERT_VERSION = """
        INSERT INTO deedpoll_guide_version (slug, version, title, summary, blocks, restored_from, published_at,
            published_by_id, published_by_name)
        VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)
        """;
    private static final String SET_PUBLISHED_VERSION = """
        UPDATE deedpoll_guide SET published_version = ? WHERE slug = ?
        """;

    private static final String LIST_VERSIONS = """
        SELECT version, published_at, published_by_name, restored_from
          FROM deedpoll_guide_version
         WHERE slug = ?
         ORDER BY version DESC
        """;
    private static final String FIND_VERSION_WHOLE = """
        SELECT slug, version, title, summary, blocks::text AS blocks, published_at, published_by_name, restored_from
          FROM deedpoll_guide_version
         WHERE slug = ? AND version = ?
        """;
    private static final String RESTORE_DRAFT = """
        UPDATE deedpoll_guide_draft
           SET title = ?, summary = ?, blocks = ?::jsonb, revision = ?, restored_from = ?, updated_at = ?,
               updated_by_id = ?, updated_by_name = ?
         WHERE slug = ? AND revision = ?
        """;

    private static final TypeReference<List<Map<String, Object>>> STORED_BLOCKS = new TypeReference<>() {
    };

    private static final RowMapper<GuideVersionEntry> VERSION_ENTRY = (row, index) -> entry(row);

    private static final RowMapper<GuideSummary> SUMMARY = (row, index) -> new GuideSummary(
        row.getString("slug"), row.getString("title"), row.getString("summary"), row.getInt("version"),
        timestamp(row, "published_at"));

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public GuidanceRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public List<GuideSummary> listPublished() {
        return jdbc.query(LIST_PUBLISHED, SUMMARY);
    }

    public Optional<PublishedGuide> findPublished(String slug) {
        return jdbc.query(FIND_PUBLISHED, (row, index) -> published(row), slug).stream().findFirst();
    }

    /** Every guide's published version and its draft, ordered by slug. */
    public List<LibraryGuide> library() {
        return jdbc.query(LIBRARY, (row, index) -> new LibraryGuide(published(row),
            row.getString("draft_blocks") == null ? null : draft(row)));
    }

    /**
     * Locks the guide's row, which every write takes first so two writes to one guide queue rather than interleave,
     * and answers its published version; empty for a slug that is not one of the 20.
     */
    public Optional<Integer> lockGuide(String slug) {
        return jdbc.query(LOCK_GUIDE, (row, index) -> row.getInt("published_version"), slug).stream().findFirst();
    }

    /** The guide's draft, locked; the caller holds the guide's lock already. */
    public Optional<GuideDraft> findDraftForUpdate(String slug) {
        return jdbc.query(FIND_DRAFT_FOR_UPDATE, (row, index) -> draft(row), slug).stream().findFirst();
    }

    /** One version of a guide, whole. */
    public Optional<PublishedGuide> findVersion(String slug, int version) {
        return jdbc.query(FIND_VERSION, (row, index) -> published(row), slug, version).stream().findFirst();
    }

    /** A guide's versions, newest first; empty for a slug that is not one of the 20. */
    public List<GuideVersionEntry> listVersions(String slug) {
        return jdbc.query(LIST_VERSIONS, VERSION_ENTRY, slug);
    }

    /** One version of a guide, whole, with who published it by name. */
    public Optional<GuideVersion> findVersionWhole(String slug, int version) {
        return jdbc.query(FIND_VERSION_WHOLE, (row, index) -> new GuideVersion(row.getString("slug"), entry(row),
            GuideContentRules.fromStored(row.getString("title"), row.getString("summary"),
                                         blocks(row.getString("blocks")))), slug, version).stream().findFirst();
    }

    /**
     * Replaces the draft's content with a restored version's, remembers {@code restoredFrom} and moves it to
     * {@code nextRevision}, only while it is still at {@code revision}; false when it was not.
     */
    public boolean restoreDraft(String slug, int revision, int nextRevision, GuideContent content, int restoredFrom,
                                LocalDateTime at, String byId, String byName) {
        return jdbc.update(RESTORE_DRAFT, content.title(), content.summary(), storedBlocks(content), nextRevision,
                           restoredFrom, Timestamp.valueOf(at), byId, byName, slug, revision) == 1;
    }

    /**
     * A new draft, one revision above any an earlier draft of the guide reached (0 for the first), which it answers;
     * the caller holds the guide's lock.
     */
    public int insertDraft(String slug, GuideContent content, Integer restoredFrom, LocalDateTime at, String byId,
                           String byName) {
        Integer revision = jdbc.queryForObject(INSERT_DRAFT, Integer.class, slug, content.title(), content.summary(),
                                               storedBlocks(content), restoredFrom, Timestamp.valueOf(at), byId,
                                               byName, slug);
        if (revision == null) {
            throw new IllegalStateException("A guide's draft could not be started");
        }
        return revision;
    }

    /**
     * Replaces the draft's content and moves it to {@code nextRevision}, only while it is still at {@code revision};
     * false when it was not.
     */
    public boolean updateDraft(String slug, int revision, int nextRevision, GuideContent content, LocalDateTime at,
                               String byId, String byName) {
        return jdbc.update(UPDATE_DRAFT, content.title(), content.summary(), storedBlocks(content), nextRevision,
                           Timestamp.valueOf(at), byId, byName, slug, revision) == 1;
    }

    /**
     * Deletes the draft, which was at {@code revision}, and keeps that revision from being used again.
     */
    public void deleteDraft(String slug, int revision) {
        jdbc.update(DELETE_DRAFT, slug);
        jdbc.update(RAISE_FLOOR, revision, slug);
    }

    /** A published version, never version 1 (only the seed writes that), and the guide moved to it. */
    public void publish(String slug, int version, GuideContent content, Integer restoredFrom, LocalDateTime at,
                        String byId, String byName) {
        jdbc.update(INSERT_VERSION, slug, version, content.title(), content.summary(), storedBlocks(content),
                    restoredFrom, Timestamp.valueOf(at), byId, byName);
        jdbc.update(SET_PUBLISHED_VERSION, version, slug);
    }

    private PublishedGuide published(ResultSet row) throws SQLException {
        return new PublishedGuide(row.getString("slug"), row.getInt("version"), timestamp(row, "published_at"),
            GuideContentRules.fromStored(row.getString("title"), row.getString("summary"),
                                         blocks(row.getString("blocks"))));
    }

    private GuideDraft draft(ResultSet row) throws SQLException {
        Integer restoredFrom = row.getObject("restored_from", Integer.class);
        return new GuideDraft(row.getString("slug"), row.getInt("revision"),
            GuideContentRules.fromStored(row.getString("draft_title"), row.getString("draft_summary"),
                                         blocks(row.getString("draft_blocks"))),
            restoredFrom, timestamp(row, "updated_at"), row.getString("updated_by_name"));
    }

    private String storedBlocks(GuideContent content) {
        try {
            return json.writeValueAsString(content.blocks().stream().map(GuideBlock::toStored).toList());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A guide's blocks could not be written", e);
        }
    }

    private List<Map<String, Object>> blocks(String text) {
        try {
            return json.readValue(text, STORED_BLOCKS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A stored guide's blocks are not readable", e);
        }
    }

    private static GuideVersionEntry entry(ResultSet row) throws SQLException {
        return new GuideVersionEntry(row.getInt("version"), timestamp(row, "published_at"),
                                     row.getString("published_by_name"), row.getObject("restored_from", Integer.class));
    }

    private static LocalDateTime timestamp(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime();
    }
}
