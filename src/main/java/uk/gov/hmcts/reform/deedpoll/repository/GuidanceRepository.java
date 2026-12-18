package uk.gov.hmcts.reform.deedpoll.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideContentRules;
import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideSummary;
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

    private static final TypeReference<List<Map<String, Object>>> STORED_BLOCKS = new TypeReference<>() {
    };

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
        return jdbc.query(FIND_PUBLISHED, (row, index) -> new PublishedGuide(
            row.getString("slug"), row.getInt("version"), timestamp(row, "published_at"),
            GuideContentRules.fromStored(row.getString("title"), row.getString("summary"),
                                         blocks(row.getString("blocks")))), slug).stream().findFirst();
    }

    private List<Map<String, Object>> blocks(String text) {
        try {
            return json.readValue(text, STORED_BLOCKS);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A stored guide's blocks are not readable", e);
        }
    }

    private static LocalDateTime timestamp(ResultSet row, String column) throws SQLException {
        Timestamp value = row.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime();
    }
}
