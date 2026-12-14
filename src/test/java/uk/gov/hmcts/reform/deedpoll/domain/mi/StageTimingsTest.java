package uk.gov.hmcts.reform.deedpoll.domain.mi;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import uk.gov.hmcts.reform.deedpoll.repository.ManagementInformationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.ManagementInformationRepository.StageTimingRow;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.hmcts.reform.deedpoll.domain.mi.StageInterval.RECEIVED_TO_READY_FOR_MASTER;
import static uk.gov.hmcts.reform.deedpoll.domain.mi.StageInterval.SIGNATURE_RECEIVED_TO_ENROLED;

class StageTimingsTest {

    private static final Instant START = Instant.parse("2026-06-30T23:30:00Z");

    private final ManagementInformationRepository repository = mock(ManagementInformationRepository.class);
    private final MiStatementTimeout timeout = mock(MiStatementTimeout.class);
    private final MutableClock clock = new MutableClock(START);

    private StageTimings timings(int minIntervals) {
        return new StageTimings(repository, timeout, mock(PlatformTransactionManager.class),
            new CitizenTimingProperties(minIntervals), clock);
    }

    @Test
    @DisplayName("asks for the 90 days to today in Europe/London, after the statement timeout")
    void windowInLondon() {
        when(repository.stageTimings(any(), any())).thenReturn(List.of());

        timings(20).medianDays(RECEIVED_TO_READY_FOR_MASTER);

        // 23:30 UTC on 30 June is 00:30 on 1 July in London.
        InOrder order = inOrder(timeout, repository);
        order.verify(timeout).apply();
        order.verify(repository).stageTimings(LocalDate.of(2026, 4, 2), LocalDate.of(2026, 7, 1));
        assertThat(timings(20).today()).isEqualTo(LocalDate.of(2026, 7, 1));
    }

    @Test
    @DisplayName("computes in a new, read-only, repeatable-read transaction, so it never joins a caller's")
    void ownTransaction() {
        when(repository.stageTimings(any(), any())).thenReturn(List.of());
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);

        new StageTimings(repository, timeout, transactions, new CitizenTimingProperties(20), clock)
            .medianDays(RECEIVED_TO_READY_FOR_MASTER);

        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactions).getTransaction(definition.capture());
        assertThat(definition.getValue().getPropagationBehavior())
            .isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(definition.getValue().isReadOnly()).isTrue();
        assertThat(definition.getValue().getIsolationLevel())
            .isEqualTo(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    @Test
    @DisplayName("while one thread recomputes an expired value, another reads the expired value without a query")
    void oneRecomputeAtATime() throws Exception {
        CountDownLatch querying = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(repository.stageTimings(any(), any()))
            .thenReturn(List.of(new StageTimingRow(RECEIVED_TO_READY_FOR_MASTER, 30, 4.0)))
            .thenAnswer(invocation -> {
                querying.countDown();
                assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                return List.of(new StageTimingRow(RECEIVED_TO_READY_FOR_MASTER, 30, 6.0));
            });
        StageTimings timings = timings(20);
        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).contains(4.0);
        clock.advance(Duration.ofHours(1));

        CompletableFuture<Optional<Double>> recompute =
            CompletableFuture.supplyAsync(() -> timings.medianDays(RECEIVED_TO_READY_FOR_MASTER));
        try {
            assertThat(querying.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).contains(4.0);
            verify(repository, times(2)).stageTimings(any(), any());
        } finally {
            release.countDown();
        }
        assertThat(recompute.get(10, TimeUnit.SECONDS)).contains(6.0);
        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).contains(6.0);
        verify(repository, times(2)).stageTimings(any(), any());
    }

    @Test
    @DisplayName("a median of fewer intervals than the threshold, or a null median, is not given")
    void threshold() {
        when(repository.stageTimings(any(), any())).thenReturn(List.of(
            new StageTimingRow(RECEIVED_TO_READY_FOR_MASTER, 20, 4.5),
            new StageTimingRow(SIGNATURE_RECEIVED_TO_ENROLED, 19, 9.0),
            new StageTimingRow(StageInterval.READY_TO_REFERRED, 50, null)));

        StageTimings timings = timings(20);

        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).contains(4.5);
        assertThat(timings.medianDays(SIGNATURE_RECEIVED_TO_ENROLED)).isEmpty();
        assertThat(timings.medianDays(StageInterval.READY_TO_REFERRED)).isEmpty();
        assertThat(timings.medianDays(StageInterval.REFERRED_TO_DECISION)).isEmpty();
    }

    @Test
    @DisplayName("is cached for an hour, then computed again")
    void cachedForAnHour() {
        when(repository.stageTimings(any(), any()))
            .thenReturn(List.of(new StageTimingRow(RECEIVED_TO_READY_FOR_MASTER, 30, 4.0)))
            .thenReturn(List.of(new StageTimingRow(RECEIVED_TO_READY_FOR_MASTER, 30, 6.0)));
        StageTimings timings = timings(20);

        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).contains(4.0);
        clock.advance(Duration.ofMinutes(59));
        assertThat(timings.medianDays(SIGNATURE_RECEIVED_TO_ENROLED)).isEmpty();
        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).contains(4.0);
        verify(repository, times(1)).stageTimings(any(), any());

        clock.advance(Duration.ofMinutes(1));
        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).contains(6.0);
        verify(repository, times(2)).stageTimings(any(), any());
    }

    @Test
    @DisplayName("a failure is never thrown, is one WARN naming the class only, and is retried after a minute")
    void failureCachedForAMinute() {
        when(repository.stageTimings(any(), any()))
            .thenThrow(new QueryTimeoutException("SELECT secret FROM somewhere"))
            .thenReturn(List.of(new StageTimingRow(RECEIVED_TO_READY_FOR_MASTER, 30, 4.0)));
        StageTimings timings = timings(20);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        Logger logger = (Logger) LoggerFactory.getLogger(StageTimings.class);
        logs.start();
        logger.addAppender(logs);
        try {
            assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).isEmpty();
            clock.advance(Duration.ofSeconds(59));
            assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).isEmpty();
            verify(repository, times(1)).stageTimings(any(), any());
        } finally {
            logger.detachAppender(logs);
        }
        assertThat(logs.list).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).endsWith(QueryTimeoutException.class.getName())
                .doesNotContain("secret");
            assertThat(event.getThrowableProxy()).isNull();
        });

        clock.advance(Duration.ofSeconds(1));
        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).contains(4.0);
    }

    @Test
    @DisplayName("a failure is cached for a minute from when it failed, so a slow timeout is not retried at once")
    void failureCachedFromWhenItFailed() {
        when(repository.stageTimings(any(), any()))
            .thenAnswer(invocation -> {
                clock.advance(Duration.ofSeconds(65));
                throw new QueryTimeoutException("timed out");
            })
            .thenReturn(List.of(new StageTimingRow(RECEIVED_TO_READY_FOR_MASTER, 30, 4.0)));
        StageTimings timings = timings(20);

        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).isEmpty();
        clock.advance(Duration.ofSeconds(59));
        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).isEmpty();
        verify(repository, times(1)).stageTimings(any(), any());

        clock.advance(Duration.ofSeconds(1));
        assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).contains(4.0);
    }

    @Test
    @DisplayName("a failing statement timeout is a failure too, never thrown")
    void timeoutFailure() {
        doThrow(new IllegalStateException("no")).when(timeout).apply();

        assertThat(timings(20).medianDays(RECEIVED_TO_READY_FOR_MASTER)).isEmpty();
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            MutableClock parent = this;
            return new Clock() {
                @Override
                public ZoneId getZone() {
                    return zone;
                }

                @Override
                public Clock withZone(ZoneId other) {
                    return parent.withZone(other);
                }

                @Override
                public Instant instant() {
                    return parent.instant();
                }
            };
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
