package uk.gov.hmcts.reform.deedpoll.config;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;

public final class PostgresLockWait {

    private PostgresLockWait() {
    }

    public static int backendPid(JdbcTemplate jdbc) {
        return Objects.requireNonNull(jdbc.queryForObject("select pg_backend_pid()", Integer.class));
    }

    public static void awaitBlockedBy(JdbcTemplate jdbc, int blockerPid) {
        await("a PostgreSQL transaction blocked by backend " + blockerPid)
            .atMost(Duration.ofSeconds(10))
            .until(() -> Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM pg_locks
                    WHERE NOT granted AND ? = ANY(pg_blocking_pids(pid))
                )
                """, Boolean.class, blockerPid)));
    }

    public static void awaitRelease(CountDownLatch release) {
        try {
            if (!release.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The test did not release the PostgreSQL transaction");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while holding the PostgreSQL transaction", interrupted);
        }
    }
}
