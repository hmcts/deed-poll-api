package uk.gov.hmcts.reform.deedpoll.ccd;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The linking sweep on a timer (plan 20261201): {@link CcdLinkingSweep#sweep()} every
 * {@code deedpoll.ccd.linking.timer.interval} on every pod, so a record is linked, and a refused attempt retried,
 * without anybody opening the case list.
 *
 * <p><strong>No switch of its own.</strong> The bean exists only while {@code deedpoll.ccd.linking.sweep.enabled} is
 * true, the same switch the case list obeys, so an environment that has not been onboarded (demo, local) calls
 * nothing in this package on a timer either. A second flag could disagree with the first.
 *
 * <p>Every pod runs it. Two at once are safe for the reason two case list requests are: each record's attempt is
 * claimed, with a lease, before CCD is called, and a claim another worker holds is skipped. The sweep's own bounds
 * apply unchanged -- {@code max-records}, {@code max-reconciliations}, {@code max-duration}, and stopping at the
 * first {@code RETRY_LATER} or {@code CCD_UNANSWERED} -- so a CCD outage costs one try on the head record per run,
 * and the head waits out its {@code notBefore} like any other.
 *
 * <p><strong>Outside any caller transaction, and never throws into the scheduler.</strong> A caller in a transaction
 * is a wiring fault and is refused before anything is read. Any failure is one WARN in fixed prose naming the
 * exception class only, never its message (a Feign message quotes a response body), and the next run tries again.
 */
@Slf4j
@Component
@EnableScheduling
@ConditionalOnProperty(name = "deedpoll.ccd.linking.sweep.enabled", havingValue = "true")
public class CcdLinkingTimer {

    private final CcdLinkingSweep sweep;

    public CcdLinkingTimer(CcdLinkingSweep sweep) {
        this.sweep = sweep;
    }

    /**
     * One run of the sweep.
     *
     * @throws IllegalStateException if called inside a transaction, where a claim would not be committed before CCD
     *                               is called and data-store's callback could not see it
     */
    @Scheduled(fixedDelayString = "${deedpoll.ccd.linking.timer.interval:PT1M}",
        initialDelayString = "${deedpoll.ccd.linking.timer.initial-delay:PT1M}")
    public void run() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The CCD linking timer must run outside any caller transaction");
        }
        try {
            sweep.sweep();
        } catch (RuntimeException failure) {
            log.warn("The CCD linking timer's run failed; the next run will try again ({})",
                     failure.getClass().getName());
        }
    }
}
