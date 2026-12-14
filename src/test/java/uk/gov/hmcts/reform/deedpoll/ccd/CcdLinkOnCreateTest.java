package uk.gov.hmcts.reform.deedpoll.ccd;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gov.hmcts.reform.deedpoll.ccd.CcdLinkingService.Result;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Linking a case straight after its create (plan 20261201, Task 3), container-free: under the sweep's switch, outside
 * any transaction, never throwing, and never holding the create for longer than {@code max-wait}.
 * {@code CcdLinkingScenariosTest} drives it through {@code POST /caseworker/cases} against the fake data-store.
 */
class CcdLinkOnCreateTest {

    private static final Duration MAX_WAIT = Duration.ofMillis(300);

    private final CcdLinkingService linking = mock(CcdLinkingService.class);
    private final Logger logger = (Logger) LoggerFactory.getLogger(CcdLinkOnCreate.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final CountDownLatch release = new CountDownLatch(1);
    private CcdLinkOnCreate onCreate;

    @BeforeEach
    void setUp() {
        logs.start();
        logger.addAppender(logs);
        onCreate = linkOnCreate(true, 1);
    }

    @AfterEach
    void tearDown() {
        release.countDown();
        onCreate.destroy();
        logger.detachAppender(logs);
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private CcdLinkOnCreate linkOnCreate(boolean enabled, int maxConcurrent) {
        return new CcdLinkOnCreate(new CcdLinkingSweepProperties(enabled, 2, 5, Duration.ofSeconds(15)),
            new CcdLinkOnCreateProperties(MAX_WAIT, maxConcurrent), linking);
    }

    @Test
    @DisplayName("links the created record, and waits for the answer")
    void linksTheCreatedRecord() {
        when(linking.link("case-1")).thenReturn(Result.LINKED);

        onCreate.linkCreated("case-1");

        verify(linking).link("case-1");
        assertThat(logs.list).isEmpty();
    }

    @Test
    @DisplayName("calls nothing while the sweep's switch is off")
    void offWithTheSweep() {
        CcdLinkOnCreate off = linkOnCreate(false, 1);
        try {
            off.linkCreated("case-1");
        } finally {
            off.destroy();
        }

        verifyNoInteractions(linking);
    }

    @Test
    @DisplayName("refuses a caller's transaction before linking anything")
    void refusesACallerTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertThatThrownBy(() -> onCreate.linkCreated("case-1")).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(linking);
    }

    @Test
    @DisplayName("never throws, and logs the exception class, never its message")
    void neverThrows() {
        when(linking.link("case-1"))
            .thenThrow(new IllegalArgumentException("data-store said {\"case_data\":\"Ada Lovelace\"}"));

        assertThatCode(() -> onCreate.linkCreated("case-1")).doesNotThrowAnyException();

        assertThat(logs.list).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("IllegalArgumentException");
            assertThat(event.getFormattedMessage()).doesNotContain("Ada Lovelace", "case_data");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    @Test
    @DisplayName("answers at max-wait when CCD stalls, and the link carries on after it")
    void boundedByMaxWait() {
        when(linking.link("case-1")).thenAnswer(invocation -> {
            release.await(10, TimeUnit.SECONDS);
            return Result.LINKED;
        });

        long started = System.nanoTime();
        onCreate.linkCreated("case-1");
        Duration waited = Duration.ofNanos(System.nanoTime() - started);

        assertThat(waited).isGreaterThanOrEqualTo(MAX_WAIT).isLessThan(Duration.ofSeconds(5));
        verify(linking).link("case-1");
    }

    @Test
    @DisplayName("with every on-create link in flight, a further create links nothing itself and does not wait")
    void fullPoolLeavesTheRecordToTheTimer() {
        when(linking.link("case-1")).thenAnswer(invocation -> {
            release.await(10, TimeUnit.SECONDS);
            return Result.LINKED;
        });
        onCreate.linkCreated("case-1");

        long started = System.nanoTime();
        onCreate.linkCreated("case-2");
        Duration waited = Duration.ofNanos(System.nanoTime() - started);

        assertThat(waited).isLessThan(MAX_WAIT);
        release.countDown();
        verify(linking, timeout(5_000)).link("case-1");
        verify(linking, never()).link("case-2");
    }

    @Test
    @DisplayName("a max-wait beyond the sweep's max-duration fails start-up")
    void maxWaitWithinMaxDuration() {
        CcdLinkingSweepProperties sweep = new CcdLinkingSweepProperties(true, 2, 5, Duration.ofSeconds(5));
        CcdLinkOnCreateProperties tooLong = new CcdLinkOnCreateProperties(Duration.ofSeconds(6), 1);

        assertThatThrownBy(() -> new CcdLinkOnCreate(sweep, tooLong, linking))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("max-wait");
        assertThatThrownBy(() -> new CcdLinkOnCreateProperties(Duration.ZERO, 1))
            .isInstanceOf(IllegalArgumentException.class);
        Duration maxWait = Duration.ofSeconds(1);
        assertThatThrownBy(() -> new CcdLinkOnCreateProperties(maxWait, 0))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
