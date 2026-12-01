package uk.gov.hmcts.reform.deedpoll.ccd;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gov.hmcts.reform.deedpoll.ccd.CcdLinkingService.Result;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Links a case to CCD straight after it is created (plan 20261201, trigger 1), so a caseworker can upload to it
 * without waiting for the timer or for somebody to open the case list.
 *
 * <p><strong>Under the sweep's switch.</strong> While {@code deedpoll.ccd.linking.sweep.enabled} is false this calls
 * nothing else in this package, so an environment that has not been onboarded links nothing on create either.
 *
 * <p><strong>Best effort, and it never changes the create's answer.</strong> It is called after the create has
 * committed and returns nothing. The link runs on a small pool of its own, and the request waits at most
 * {@code max-wait} for it: past that the create answers and the link carries on, which is safe because
 * {@link CcdLinkingService#link} is safe from any number of workers. A pool already full of stalled links takes no
 * more, and that create links nothing itself. Whatever is not linked is still due, and {@link CcdLinkingTimer} takes
 * it. A failure is logged in fixed prose by exception class only, as the sweep logs one.
 *
 * <p><strong>Never inside a transaction</strong>, for the sweep's reason: the claim must be committed before CCD is
 * called. Not an {@code afterCommit} callback either, where the create's transaction is still bound to the thread.
 * A caller in a transaction is a wiring fault, and is refused before anything is read.
 */
@Slf4j
@Component
public class CcdLinkOnCreate implements DisposableBean {

    private final CcdLinkingSweepProperties sweep;
    private final CcdLinkOnCreateProperties properties;
    private final CcdLinkingService linking;
    private final ThreadPoolExecutor pool;

    public CcdLinkOnCreate(CcdLinkingSweepProperties sweep, CcdLinkOnCreateProperties properties,
                           CcdLinkingService linking) {
        if (properties.maxWait().compareTo(sweep.maxDuration()) > 0) {
            throw new IllegalArgumentException(
                "deedpoll.ccd.linking.on-create.max-wait must not exceed deedpoll.ccd.linking.sweep.max-duration");
        }
        this.sweep = sweep;
        this.properties = properties;
        this.linking = linking;
        AtomicInteger threads = new AtomicInteger();
        // No queue: a link that cannot start now is the timer's, rather than waiting behind a stalled CCD.
        this.pool = new ThreadPoolExecutor(0, properties.maxConcurrent(), 1, TimeUnit.MINUTES,
            new SynchronousQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "ccd-link-on-create-" + threads.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    }

    /**
     * Links one newly created record, waiting at most {@code max-wait}, if linking is switched on.
     *
     * @throws IllegalStateException if called inside a transaction
     */
    public void linkCreated(String deedPollId) {
        if (!sweep.enabled()) {
            return;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A created case must be linked to CCD outside any transaction");
        }
        Future<?> link;
        try {
            link = pool.submit(() -> linkQuietly(deedPollId));
        } catch (RejectedExecutionException busy) {
            log.info("A created case's CCD link was left to the timer: every on-create link is already in flight");
            return;
        }
        try {
            link.get(properties.maxWait().toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException stillRunning) {
            log.info("A created case's CCD link is still running at max-wait; the create answers without it");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException unexpected) {
            // linkQuietly catches every RuntimeException; an Error is all that reaches here.
            log.warn("A created case's CCD link failed: {}", unexpected.getCause().getClass().getSimpleName());
        }
    }

    private void linkQuietly(String deedPollId) {
        try {
            Result result = linking.link(deedPollId);
            if (result != Result.LINKED && result != Result.ALREADY_LINKED) {
                log.info("A created case's CCD link ended {}; the timer will carry it on", result);
            }
        } catch (RuntimeException failure) {
            log.warn("A created case's CCD link failed; the timer will try again: {}",
                failure.getClass().getSimpleName());
        }
    }

    @Override
    public void destroy() {
        // Not shutdownNow: an interrupted link leaves a claim to expire. What is in flight finishes or times out.
        pool.shutdown();
    }
}
