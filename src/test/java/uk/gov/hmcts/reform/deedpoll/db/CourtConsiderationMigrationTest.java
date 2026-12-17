package uk.gov.hmcts.reform.deedpoll.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * V69 (plan 20261217-citizen-court-consideration, decisions 3 and 5): the two citizen-answer columns and their
 * CHECKs, the "Evidence for a request to the court" type at its fixed id, and the stage field CHECK's fourth name.
 */
@Tag("requires-docker")
@Testcontainers
class CourtConsiderationMigrationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String TYPE_ID = "052f5cf9-2a97-50d6-b868-26956c12dfdf";
    private static final String TYPE_NAME = "Evidence for a request to the court";

    private static JdbcTemplate jdbc;

    @BeforeAll
    static void migrate() {
        String url = ContainerDatabase.awaitJdbcUrl(POSTGRES);
        var source = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("68").load().migrate();
        var latest = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("69").load();
        assertThat(latest.migrate().migrationsExecuted).isOne();
        latest.validate();
        jdbc = new JdbcTemplate(source);
    }

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_deedpoll");
    }

    private void insertCase(String considerations, String details) {
        jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\", \"citizenConsiderations\", "
            + "\"citizenConsiderationDetails\") VALUES ('case', now(), ?::varchar(32)[], ?)", considerations, details);
    }

    private static void assertRefusedBy(Runnable write, String constraint) {
        assertThatThrownBy(write::run).satisfies(refusal -> {
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(refusal);
            assertThat(cause).isInstanceOf(SQLException.class).hasMessageContaining("\"" + constraint + "\"");
            assertThat(((SQLException) cause).getSQLState()).isEqualTo("23514");
        });
    }

    @Test
    @DisplayName("never asked, nothing to consider, and reasons with their details are all accepted")
    void acceptsTheThreeAnswers() {
        insertCase(null, null);
        clean();
        insertCase("{}", null);
        clean();
        insertCase("{NonPublication,DomesticAbuse,SeparatedOrEstranged,DeclarantRequirementsNotMet,Other}", "x");
        clean();
        insertCase("{Other}", null);
        assertThat(jdbc.queryForObject("SELECT cardinality(\"citizenConsiderations\") FROM deedpoll_deedpoll",
            Integer.class)).isOne();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{None}", "{Gazette}", "{Other,nonpublication}", "{Other,NULL}"})
    @DisplayName("an element that is not one of the five reason codes is refused")
    void refusesAnUnknownCode(String considerations) {
        assertRefusedBy(() -> insertCase(considerations, null), "deedpoll_deedpoll_citizen_considerations_check");
    }

    @Test
    @DisplayName("details are refused without a reason: with the empty array or with no answer at all")
    void refusesDetailsWithoutAReason() {
        String check = "deedpoll_deedpoll_citizen_consideration_details_check";
        assertRefusedBy(() -> insertCase("{}", "x"), check);
        assertRefusedBy(() -> insertCase(null, "x"), check);
        assertRefusedBy(() -> insertCase("{Other}", ""), check);
    }

    @Test
    @DisplayName("details are capped at 1,000 characters, with a CRLF counted once")
    void capsTheDetails() {
        insertCase("{Other}", "a".repeat(1000));
        clean();
        // 998 characters and one CRLF: 1,000 counted, 1,001 stored.
        insertCase("{Other}", "a".repeat(499) + "\r\n" + "a".repeat(499));
        clean();
        final String check = "deedpoll_deedpoll_citizen_consideration_details_check";
        assertRefusedBy(() -> insertCase("{Other}", "a".repeat(1001)), check);
        assertRefusedBy(() -> insertCase("{Other}", "a".repeat(500) + "\r\n" + "a".repeat(500)), check);
    }

    @Test
    @DisplayName("the type is seeded once at its fixed id, for any case type and marital status; a re-run adds none")
    void seedsTheTypeIdempotently() throws IOException {
        assertThat(jdbc.queryForObject("""
            SELECT name FROM deedpoll_supportingdocumenttype
             WHERE id = ? AND cardinality("applicableTypes") = 0 AND cardinality("applicableMaritalStatuses") = 0
            """, String.class, TYPE_ID)).isEqualTo(TYPE_NAME);
        long types = jdbc.queryForObject("SELECT count(*) FROM deedpoll_supportingdocumenttype", Long.class);

        jdbc.execute(seed());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_supportingdocumenttype", Long.class))
            .isEqualTo(types);

        // An environment that already holds the name under another id keeps it, and gets no second row.
        jdbc.update("UPDATE deedpoll_supportingdocumenttype SET id = 'already-here' WHERE id = ?", TYPE_ID);
        jdbc.execute(seed());
        assertThat(jdbc.queryForList("SELECT id FROM deedpoll_supportingdocumenttype WHERE name = ?", String.class,
            TYPE_NAME)).containsExactly("already-here");
        jdbc.update("UPDATE deedpoll_supportingdocumenttype SET id = ? WHERE id = 'already-here'", TYPE_ID);
    }

    @Test
    @DisplayName("the stage field CHECK names the fourth upload field beside the other three")
    void widensTheStageFieldCheck() {
        String definition = jdbc.queryForObject(
            "SELECT pg_get_constraintdef(oid) FROM pg_constraint WHERE conname = 'deedpoll_ownedstage_field_check'",
            String.class);
        assertThat(definition).contains("'courtconsiderationdocuments_multiupload_1'",
            "'ajuploadsupporting_multiupload_1'", "'consentlettertolodgeonbehalfofanadult_multiupload_1'",
            "'minorsconsentletter_multiupload_1'");
    }

    /** V69's seed statement alone, as an operator's repair would re-run it. */
    private static String seed() throws IOException {
        String sql = new String(CourtConsiderationMigrationTest.class.getResourceAsStream(
            "/db/migration/V69__citizen_court_consideration.sql").readAllBytes(), StandardCharsets.UTF_8);
        int start = sql.indexOf("INSERT INTO \"deedpoll_supportingdocumenttype\"");
        int end = sql.indexOf("DO NOTHING;", start) + "DO NOTHING;".length();
        return sql.substring(start, end);
    }
}
