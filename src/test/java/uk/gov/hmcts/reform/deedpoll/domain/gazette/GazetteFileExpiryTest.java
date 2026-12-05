package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.entity.AuditClock;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Real PostgreSQL; Gazette delivery is left disabled on purpose, because the sweep must not depend on it. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = "deedpoll.gazette.enabled=false")
class GazetteFileExpiryTest extends AbstractPostgresContainerTest {
    private static final String SUBJECT = "gazette-expiry-test";

    @Autowired
    private GazetteFileExpiry expiry;
    @Autowired
    private GazetteRequestRepository requests;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private org.springframework.context.ApplicationContext context;

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_gazette_request_file_content WHERE batch_id IN "
            + "(SELECT id FROM deedpoll_gazette_request WHERE submitted_by_id = ?)", SUBJECT);
        jdbc.update("DELETE FROM deedpoll_gazette_request_file WHERE batch_id IN "
            + "(SELECT id FROM deedpoll_gazette_request WHERE submitted_by_id = ?)", SUBJECT);
        jdbc.update("DELETE FROM deedpoll_gazette_request WHERE submitted_by_id = ?", SUBJECT);
    }

    private UUID stored(LocalDateTime expiresAt) {
        UUID id = UUID.randomUUID();
        byte[] bytes = ("workbook-" + id).getBytes(StandardCharsets.UTF_8);
        String hash;
        try {
            hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        jdbc.update("""
            INSERT INTO deedpoll_gazette_request (id, request_id, payload_hash, selection_fingerprint,
                submitted_by_id, submitted_by_name, submitted_at, recipient_email, recipient_revision, adult_count,
                minor_count, template_id, reply_to_id, retention_weeks, confirm_email, owner, lease_until, state,
                send_started_at, settled_at, provider_notification_id, template_version)
            VALUES (?, ?, repeat('a', 64), 'f', ?, 'Expiry', now() - interval '100 days', 'g@example.com', 1, 1, 0,
                ?, ?, 4, true, ?, now() - interval '99 days', 'Sent', now() - interval '100 days',
                now() - interval '100 days', ?, 1)
            """, id, UUID.randomUUID(), SUBJECT, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID());
        jdbc.update("INSERT INTO deedpoll_gazette_request_file VALUES (?, 'adult', 'gazette-adult.xlsx', 1, ?, ?)",
            id, bytes.length, hash);
        requests.fileContent(id, "adult", bytes, hash, expiresAt, null);
        return id;
    }

    private boolean held(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM deedpoll_gazette_request_file_content WHERE batch_id = ?)",
            Boolean.class, id));
    }

    @Test
    void deletesOnlyExpiredRows() {
        UUID past = stored(AuditClock.now().minusDays(1));
        UUID future = stored(AuditClock.now().plusDays(1));
        assertThat(expiry.run()).isGreaterThanOrEqualTo(1);
        assertThat(held(past)).isFalse();
        assertThat(held(future)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_gazette_request_file WHERE batch_id = ?",
            Integer.class, past)).isEqualTo(1);
    }

    @Test
    void concurrentRunsNeverDeleteOneRowTwice() throws Exception {
        int rows = 8;
        for (int i = 0; i < rows; i++) {
            stored(AuditClock.now().minusHours(1 + i));
        }
        int before = jdbc.queryForObject("SELECT count(*) FROM deedpoll_gazette_request_file_content "
            + "WHERE expires_at <= now()", Integer.class);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            Callable<Integer> run = () -> {
                go.await();
                int total = 0;
                for (int n = expiry.run(); n > 0; n = expiry.run()) {
                    total += n;
                }
                return total;
            };
            Future<Integer> a = pool.submit(run);
            Future<Integer> b = pool.submit(run);
            go.countDown();
            assertThat(a.get() + b.get()).isEqualTo(before);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_gazette_request_file_content "
            + "WHERE expires_at <= now()", Integer.class)).isZero();
    }

    @Test
    void anExpiredRowIsRefusedByReadsBeforeTheSweepReachesIt() {
        UUID id = stored(AuditClock.now().minusSeconds(1));
        assertThat(requests.storedContent(id, "adult", AuditClock.now())).isEmpty();
        assertThat(held(id)).isTrue();
    }

    @Test
    void runsWithGazetteDisabledAndIsOnByDefault() {
        assertThat(context.getEnvironment().getProperty("deedpoll.gazette.enabled", Boolean.class)).isFalse();
        assertThat(context.getBeansOfType(GazetteFileExpiryTimer.class)).hasSize(1);
        UUID id = stored(AuditClock.now().minusDays(1));
        expiry.run();
        assertThat(held(id)).isFalse();
    }

    @Test
    void theTimerIsPresentWhenUnsetAndAbsentOnlyWhenSwitchedOff() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(GazetteFileExpiry.class, () -> mock(GazetteFileExpiry.class))
            .withUserConfiguration(GazetteFileExpiryTimer.class);
        runner.run(c -> assertThat(c).hasSingleBean(GazetteFileExpiryTimer.class));
        runner.withPropertyValues("deedpoll.gazette.file-expiry.enabled=true")
            .run(c -> assertThat(c).hasSingleBean(GazetteFileExpiryTimer.class));
        runner.withPropertyValues("deedpoll.gazette.file-expiry.enabled=false")
            .run(c -> assertThat(c).doesNotHaveBean(GazetteFileExpiryTimer.class));
    }
}
