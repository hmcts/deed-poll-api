package uk.gov.hmcts.reform.deedpoll.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Upgrade populated history, including the same case in more than one old batch. */
@Tag("requires-docker")
@Testcontainers
class GazetteLedgerUpgradeTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void preservesHistoricalEvidenceAndBackfillsOnePermanentReservationPerCase() {
        String url = ContainerDatabase.awaitJdbcUrl(POSTGRES);
        var source = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("33").load().migrate();
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\") VALUES ('one', now()), ('two', now())");
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        jdbc.update("INSERT INTO deedpoll_gazette_notice_batch VALUES (?, '2026-01-01', 'subject', 'Original', ?, 2)",
            first, UUID.randomUUID());
        jdbc.update("INSERT INTO deedpoll_gazette_notice_batch VALUES (?, '2026-02-01', 'subject', 'Later', ?, 1)",
            second, UUID.randomUUID());
        jdbc.update("INSERT INTO deedpoll_gazette_notice_batch_case "
            + "VALUES (?, 'one', 'old-one'), (?, 'two', 'old-two')",
            first, first);
        jdbc.update("INSERT INTO deedpoll_gazette_notice_batch_case VALUES (?, 'one', 'later-one')", second);
        var batches = jdbc.queryForList("SELECT * FROM deedpoll_gazette_notice_batch ORDER BY id");
        final var members = jdbc.queryForList(
            "SELECT * FROM deedpoll_gazette_notice_batch_case ORDER BY batch_id, deed_poll_id");
        var upgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("34").load();
        assertThat(upgrade.migrate().migrationsExecuted).isOne();
        upgrade.validate();
        assertThat(jdbc.queryForList("SELECT * FROM deedpoll_gazette_notice_batch ORDER BY id")).isEqualTo(batches);
        assertThat(jdbc.queryForList(
            "SELECT * FROM deedpoll_gazette_notice_batch_case ORDER BY batch_id, deed_poll_id"))
            .isEqualTo(members);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_gazette_request", Integer.class)).isZero();
        assertThat(jdbc.queryForList("SELECT sent_batch_id FROM deedpoll_gazette_reservation ORDER BY deed_poll_id",
            UUID.class)).containsExactly(first, first);
        assertThat(jdbc.queryForObject(
            "SELECT count(request_batch_id) FROM deedpoll_gazette_reservation", Integer.class))
            .isZero();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM deedpoll_deedpoll WHERE id = 'one'"))
            .isInstanceOf(DataAccessException.class);
        assertThat(upgrade.migrate().migrationsExecuted).isZero();
    }

    @Test
    void fourGroupMigrationKeepsLegacyFilesAndRequiresAPasswordUntilV61() {
        String url = ContainerDatabase.awaitJdbcUrl(POSTGRES);
        var source = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("59").load().migrate();
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\") VALUES ('g-one', now())");
        UUID legacy = batch(jdbc, 1, 0);
        jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, 'g-one', 'ref', 'adult')", legacy);
        file(jdbc, legacy, "adult", new byte[] {1, 2, 3});

        var upgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("60").load();
        assertThat(upgrade.migrate().migrationsExecuted).isOne();
        upgrade.validate();

        assertThat(jdbc.queryForList("SELECT batch_id, kind, content, sha256, expires_at "
            + "FROM deedpoll_gazette_request_file_content")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT file_password FROM deedpoll_gazette_request_file_content", String.class))
            .isNull();

        UUID fresh = batch(jdbc, 1, 0);
        jdbc.update("INSERT INTO deedpoll_gazette_request_case "
            + "VALUES (?, 'g-one', 'ref', 'adult-not-referred')", fresh);
        byte[] bytes = {9, 8, 7, 6};
        file(jdbc, fresh, "adult-not-referred", bytes);
        // A new kind with a password is stored, and the stored hash is of the stored (encrypted) bytes.
        jdbc.update("INSERT INTO deedpoll_gazette_request_file_content "
            + "(batch_id, kind, content, sha256, expires_at, file_password) "
            + "VALUES (?, 'adult-not-referred', ?, encode(sha256(?::bytea), 'hex'), now(), 'secret-value')",
            fresh, bytes, bytes);
        // The same kind with no password is refused.
        UUID other = batch(jdbc, 0, 1);
        jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, 'g-one', 'ref', 'minor-referred')", other);
        file(jdbc, other, "minor-referred", bytes);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO deedpoll_gazette_request_file_content "
            + "(batch_id, kind, content, sha256, expires_at) "
            + "VALUES (?, 'minor-referred', ?, encode(sha256(?::bytea), 'hex'), now())", other, bytes, bytes))
            .isInstanceOf(DataAccessException.class);
        // The stored hash must be the content's.
        assertThatThrownBy(() -> jdbc.update("INSERT INTO deedpoll_gazette_request_file_content "
            + "(batch_id, kind, content, sha256, expires_at, file_password) "
            + "VALUES (?, 'minor-referred', ?, repeat('a', 64), now(), 'secret-value')", other, bytes))
            .isInstanceOf(DataAccessException.class);
        // An unknown kind is refused.
        assertThatThrownBy(() -> jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, 'g-one', 'r', 'x')",
            other)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO deedpoll_gazette_request_file "
            + "VALUES (?, 'adult-other', 'gazette-adult-other.xlsx', 1, 1, repeat('a', 64))", other))
            .isInstanceOf(DataAccessException.class);
    }

    @Test
    void plainFilesMigrationAllowsANullPasswordAndLeavesLegacyRowsUntouched() {
        String url = ContainerDatabase.awaitJdbcUrl(POSTGRES);
        var source = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("60").load().migrate();
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\") VALUES ('g-one', now())");
        UUID legacy = batch(jdbc, 1, 0);
        jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, 'g-one', 'ref', 'adult')", legacy);
        file(jdbc, legacy, "adult", new byte[] {1, 2, 3});
        UUID refused = batch(jdbc, 1, 0);
        jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, 'g-one', 'ref', 'adult-not-referred')",
            refused);
        byte[] encrypted = {5, 5, 5};
        file(jdbc, refused, "adult-not-referred", encrypted);
        jdbc.update("INSERT INTO deedpoll_gazette_request_file_content "
            + "(batch_id, kind, content, sha256, expires_at, file_password) "
            + "VALUES (?, 'adult-not-referred', ?, encode(sha256(?::bytea), 'hex'), now(), 'old-secret')",
            refused, encrypted, encrypted);

        var upgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("61").load();
        assertThat(upgrade.migrate().migrationsExecuted).isOne();
        upgrade.validate();

        assertThat(jdbc.queryForObject("SELECT file_password FROM deedpoll_gazette_request_file_content "
            + "WHERE batch_id = ?", String.class, refused)).isEqualTo("old-secret");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_gazette_request_file_content", Integer.class))
            .isEqualTo(2);

        UUID fresh = batch(jdbc, 0, 1);
        jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, 'g-one', 'ref', 'minor-referred')", fresh);
        byte[] plain = {'P', 'K', 3, 4};
        file(jdbc, fresh, "minor-referred", plain);
        jdbc.update("INSERT INTO deedpoll_gazette_request_file_content "
            + "(batch_id, kind, content, sha256, expires_at) "
            + "VALUES (?, 'minor-referred', ?, encode(sha256(?::bytea), 'hex'), now())", fresh, plain, plain);
        assertThat(jdbc.queryForObject("SELECT file_password FROM deedpoll_gazette_request_file_content "
            + "WHERE batch_id = ?", String.class, fresh)).isNull();
    }

    @Test
    void minorsSheetMigrationLeavesLegacyAndFourSheetRowsAndAdmitsMinorsInEveryTable() {
        String url = ContainerDatabase.awaitJdbcUrl(POSTGRES);
        var source = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(source).cleanDisabled(false).load().clean();
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("67").load().migrate();
        var jdbc = new JdbcTemplate(source);
        jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\") VALUES ('g-one', now())");
        // Before V68 the merged sheet's kind is refused, so the upgrade is what admits it.
        UUID early = batch(jdbc, 0, 1);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO deedpoll_gazette_request_case "
            + "VALUES (?, 'g-one', 'ref', 'minors')", early)).isInstanceOf(DataAccessException.class);

        UUID legacy = batch(jdbc, 1, 1);
        jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, 'g-one', 'ref', 'adult')", legacy);
        file(jdbc, legacy, "adult", new byte[] {1, 2, 3});
        file(jdbc, legacy, "minor", new byte[] {4, 5});
        UUID fourSheets = batch(jdbc, 2, 2);
        for (String kind : new String[] {"adult-referred", "adult-not-referred", "minor-referred",
            "minor-not-referred"}) {
            byte[] bytes = kind.getBytes(StandardCharsets.UTF_8);
            file(jdbc, fourSheets, kind, bytes);
            content(jdbc, fourSheets, kind, bytes);
        }
        jdbc.update("INSERT INTO deedpoll_gazette_request_case "
            + "VALUES (?, 'g-one', 'ref', 'minor-not-referred')", fourSheets);
        final var cases = jdbc.queryForList("SELECT * FROM deedpoll_gazette_request_case ORDER BY batch_id, kind");
        final var files = jdbc.queryForList("SELECT * FROM deedpoll_gazette_request_file ORDER BY batch_id, kind");
        // Content is compared as hex, because a byte array in a row map compares by identity.
        final String contentRows = "SELECT batch_id, kind, encode(content, 'hex') AS content, sha256, expires_at, "
            + "file_password FROM deedpoll_gazette_request_file_content ORDER BY batch_id, kind";
        final var contents = jdbc.queryForList(contentRows);

        var upgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration").target("68").load();
        assertThat(upgrade.migrate().migrationsExecuted).isOne();
        upgrade.validate();

        assertThat(jdbc.queryForList("SELECT * FROM deedpoll_gazette_request_case ORDER BY batch_id, kind"))
            .isEqualTo(cases);
        assertThat(jdbc.queryForList("SELECT * FROM deedpoll_gazette_request_file ORDER BY batch_id, kind"))
            .isEqualTo(files);
        assertThat(jdbc.queryForList(contentRows)).isEqualTo(contents);
        assertThat(files).hasSize(6);
        assertThat(contents).hasSize(5);

        UUID fresh = batch(jdbc, 0, 1);
        jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, 'g-one', 'ref', 'minors')", fresh);
        byte[] plain = {'P', 'K', 3, 4};
        file(jdbc, fresh, "minors", plain);
        content(jdbc, fresh, "minors", plain);
        assertThat(jdbc.queryForObject("SELECT filename FROM deedpoll_gazette_request_file WHERE batch_id = ?",
            String.class, fresh)).isEqualTo("gazette-minors.xlsx");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_gazette_request_file_content "
            + "WHERE batch_id = ? AND kind = 'minors'", Integer.class, fresh)).isOne();
        // An unknown kind is still refused.
        assertThatThrownBy(() -> jdbc.update("INSERT INTO deedpoll_gazette_request_case VALUES (?, 'g-one', 'r', 'x')",
            fresh)).isInstanceOf(DataAccessException.class);
    }

    private static void content(JdbcTemplate jdbc, UUID batch, String kind, byte[] bytes) {
        jdbc.update("INSERT INTO deedpoll_gazette_request_file_content (batch_id, kind, content, sha256, expires_at) "
            + "VALUES (?, ?, ?, encode(sha256(?::bytea), 'hex'), now())", batch, kind, bytes, bytes);
    }

    private static UUID batch(JdbcTemplate jdbc, int adults, int minors) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO deedpoll_gazette_request (id, request_id, payload_hash, selection_fingerprint, "
            + "submitted_by_id, submitted_by_name, submitted_at, recipient_email, recipient_revision, adult_count, "
            + "minor_count, template_id, reply_to_id, retention_weeks, confirm_email, owner, lease_until, state) "
            + "VALUES (?, ?, repeat('a', 64), 'f', 's', 'n', now(), 'a@b.c', 1, ?, ?, ?, ?, 4, true, ?, "
            + "now() + interval '5 minutes', 'Preparing')",
            id, UUID.randomUUID(), adults, minors, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        return id;
    }

    private static void file(JdbcTemplate jdbc, UUID batch, String kind, byte[] bytes) {
        jdbc.update("INSERT INTO deedpoll_gazette_request_file VALUES (?, ?, 'gazette-' || ? || '.xlsx', 1, ?, "
            + "encode(sha256(?::bytea), 'hex'))", batch, kind, kind, bytes.length, bytes);
        if (kind.equals("adult")) {
            jdbc.update("INSERT INTO deedpoll_gazette_request_file_content (batch_id, kind, content, sha256, "
                + "expires_at) VALUES (?, ?, ?, encode(sha256(?::bytea), 'hex'), now())", batch, kind, bytes, bytes);
        }
    }
}
