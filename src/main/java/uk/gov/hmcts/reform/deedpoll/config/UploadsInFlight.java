package uk.gov.hmcts.reform.deedpoll.config;

import java.util.concurrent.Semaphore;

/**
 * The per-pod in-flight upload cap ({@link RateLimitProperties#uploadInFlight()}), one {@link Semaphore} shared by the
 * staff upload ({@link RateLimitFilter}) and the citizen upload ({@link CitizenRateLimitFilter}), because both buffer
 * the whole file in this pod's heap. Not a filter: a bean only so that the two chains are given the same permits.
 */
public class UploadsInFlight {

    private final int permits;
    private final Semaphore semaphore;

    public UploadsInFlight(int permits) {
        this.permits = permits;
        this.semaphore = new Semaphore(permits);
    }

    /** Takes a permit without waiting, or answers false. */
    public boolean tryAcquire() {
        return semaphore.tryAcquire();
    }

    /**
     * Gives a permit back; call it in {@code finally} after a successful {@link #tryAcquire()}.
     */
    public void release() {
        semaphore.release();
    }

    /** How many uploads one pod admits at once. */
    public int permits() {
        return permits;
    }
}
