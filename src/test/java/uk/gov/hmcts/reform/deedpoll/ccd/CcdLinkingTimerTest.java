package uk.gov.hmcts.reform.deedpoll.ccd;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The CCD linking timer (plan 20261201, Task 2), container-free: it runs the sweep, never throws into the scheduler,
 * logs a failure by exception class only, refuses a caller transaction, and exists only while the sweep's own switch
 * is on. {@code CcdLinkingScenariosTest} drives it against the fake data-store.
 */
class CcdLinkingTimerTest {

    private final CcdLinkingSweep sweep = mock(CcdLinkingSweep.class);
    private final CcdLinkingTimer timer = new CcdLinkingTimer(sweep);
    private final Logger logger = (Logger) LoggerFactory.getLogger(CcdLinkingTimer.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void capture() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void release() {
        logger.detachAppender(logs);
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    @DisplayName("runs the sweep")
    void runsTheSweep() {
        timer.run();

        verify(sweep).sweep();
    }

    @Test
    @DisplayName("never throws into the scheduler, and logs the exception class, never its message")
    void neverThrows() {
        doThrow(new IllegalArgumentException("data-store said {\"case_data\":\"Ada Lovelace\"}")).when(sweep).sweep();

        assertThatCode(timer::run).doesNotThrowAnyException();

        assertThat(logs.list).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains(
                "The CCD linking timer's run failed; the next run will try again",
                IllegalArgumentException.class.getName());
            assertThat(event.getFormattedMessage()).doesNotContain("Ada Lovelace", "case_data");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    @Test
    @DisplayName("refuses to run inside a caller's transaction, before sweeping anything")
    void refusesACallerTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);

        assertThatThrownBy(timer::run).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(sweep);
    }

    @Test
    @DisplayName("is scheduled at a fixed delay from deedpoll.ccd.linking.timer, after its own initial delay")
    void isScheduledFromTheTimerSettings() throws Exception {
        Scheduled scheduled = CcdLinkingTimer.class.getMethod("run").getAnnotation(Scheduled.class);

        assertThat(scheduled.fixedDelayString()).isEqualTo("${deedpoll.ccd.linking.timer.interval:PT1M}");
        assertThat(scheduled.initialDelayString()).isEqualTo("${deedpoll.ccd.linking.timer.initial-delay:PT1M}");
    }

    @Test
    @DisplayName("is a bean only while the sweep is switched on: absent by default and when it is false")
    void followsTheSweepSwitch() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(CcdLinkingSweep.class, () -> sweep)
            .withUserConfiguration(CcdLinkingTimer.class);

        runner.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(CcdLinkingTimer.class));
        runner.withPropertyValues("deedpoll.ccd.linking.sweep.enabled=false")
            .run(context -> assertThat(context).doesNotHaveBean(CcdLinkingTimer.class));
        runner.withPropertyValues("deedpoll.ccd.linking.sweep.enabled=true",
                                  "deedpoll.ccd.linking.timer.interval=PT5M",
                                  "deedpoll.ccd.linking.timer.initial-delay=PT24H")
            .run(context -> assertThat(context).hasNotFailed().hasSingleBean(CcdLinkingTimer.class));
    }

    @Test
    @DisplayName("application.yaml runs it every minute after a minute, leaves the sweep off, and keeps the outage "
        + "window, the create's bound and a scheduler pool")
    void applicationYamlDefaults() throws Exception {
        String yaml;
        try (InputStream in = getClass().getResourceAsStream("/application.yaml")) {
            yaml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(Arrays.asList(yaml.split("\n")))
            .anySatisfy(line -> assertThat(line.trim())
                .isEqualTo("interval: ${CCD_LINKING_TIMER_INTERVAL:PT1M}"))
            .anySatisfy(line -> assertThat(line.trim())
                .isEqualTo("initial-delay: ${CCD_LINKING_TIMER_INITIAL_DELAY:PT1M}"))
            .anySatisfy(line -> assertThat(line.trim())
                .isEqualTo("enabled: ${CCD_LINKING_SWEEP_ENABLED:false}"))
            // 15 tries capped at an hour span about 8.5 hours (CcdLinkingRuleTest): fewer, or no cap, and the
            // timer's every-minute runs turn a short CCD outage into a table of NeedsRepair.
            .anySatisfy(line -> assertThat(line.trim())
                .isEqualTo("max-attempts: ${CCD_LINKING_MAX_ATTEMPTS:15}"))
            .anySatisfy(line -> assertThat(line.trim())
                .isEqualTo("retry-after: ${CCD_LINKING_RETRY_AFTER:PT5M}"))
            .anySatisfy(line -> assertThat(line.trim())
                .isEqualTo("max-retry-after: ${CCD_LINKING_MAX_RETRY_AFTER:PT1H}"))
            // Inside admin's 10-second create timeout.
            .anySatisfy(line -> assertThat(line.trim())
                .isEqualTo("max-wait: ${CCD_LINKING_ON_CREATE_MAX_WAIT:PT5S}"))
            .anySatisfy(line -> assertThat(line.trim())
                .isEqualTo("max-concurrent: ${CCD_LINKING_ON_CREATE_MAX_CONCURRENT:4}"))
            // More than Boot's one thread, so a stalled linking run does not hold every other timer.
            .anySatisfy(line -> assertThat(line.trim())
                .isEqualTo("size: ${TASK_SCHEDULING_POOL_SIZE:4}"));
    }
}
