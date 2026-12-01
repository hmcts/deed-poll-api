package uk.gov.hmcts.reform.deedpoll.ccd;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * How the linking operation paces itself: {@code deedpoll.ccd.linking}.
 *
 * <p>None of the six is an external identifier, so none is a placeholder; each has a working default in
 * {@code application.yaml}, and a value that would make the operation unsafe refuses to start instead.
 *
 * @param worker      who holds a claim, for attribution and diagnosis -- the pod's name in a deployment, never a
 *                    user's
 * @param lease       how long a claim holds before reconciliation may take the attempt off its worker. It has to
 *                    outlast one whole conversation with CCD -- two tokens, a start and a submit -- or a live
 *                    worker's attempt is taken from under it
 * @param settleAfter how long an attempt may sit in {@code AwaitingConfirmation} with nothing to confirm before it
 *                    becomes {@code NeedsRepair}: long enough for a submission still in flight to have reached this
 *                    service's persistence API and committed its binding
 * @param maxAttempts how many claims an attempt gets for refusals that created nothing, before it becomes
 *                    {@code NeedsRepair} rather than going round again. With the defaults ({@code retry-after} PT5M,
 *                    {@code max-retry-after} PT1H, 15 tries) the waits after tries 1 to 11 are 5, 10, ... 55 minutes
 *                    (330 minutes), and after tries 12 to 14 the cap's 60 each (180 more), so the fifteenth try comes
 *                    about 8.5 hours after the first: a working day of CCD outage leaves records {@code Pending},
 *                    not {@code NeedsRepair}. A timer runs every minute, so the waits, not the runs, set that window
 * @param retryAfter  how long an attempt released after a refusal waits before its next claim, for each claim it
 *                    has had: long enough that a sweep on every list request does not spend all its tries on one
 *                    CCD outage
 * @param maxRetryAfter the longest any one of those waits may be, however many claims the attempt has had: at least
 *                    {@code retry-after}, so the back-off grows to it and then holds
 */
@ConfigurationProperties(prefix = "deedpoll.ccd.linking")
public record CcdLinkingProperties(String worker,
                                   Duration lease,
                                   Duration settleAfter,
                                   int maxAttempts,
                                   Duration retryAfter,
                                   Duration maxRetryAfter) {

    /**
     * V22's {@code "claimedBy"} is 200 characters, and a claim adds a separator and a 36-character token.
     */
    static final int MAX_WORKER_LENGTH = 200 - 37;

    public CcdLinkingProperties {
        if (worker == null || worker.isBlank()) {
            throw new IllegalArgumentException("deedpoll.ccd.linking.worker must be set");
        }
        worker = worker.trim();
        if (worker.length() > MAX_WORKER_LENGTH) {
            throw new IllegalArgumentException(
                "deedpoll.ccd.linking.worker must be at most " + MAX_WORKER_LENGTH + " characters");
        }
        requirePositive("lease", lease);
        requirePositive("settle-after", settleAfter);
        requirePositive("retry-after", retryAfter);
        requirePositive("max-retry-after", maxRetryAfter);
        if (maxRetryAfter.compareTo(retryAfter) < 0) {
            throw new IllegalArgumentException(
                "deedpoll.ccd.linking.max-retry-after must be at least deedpoll.ccd.linking.retry-after");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("deedpoll.ccd.linking.max-attempts must be at least 1");
        }
    }

    private static void requirePositive(String key, Duration value) {
        if (value == null || value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException("deedpoll.ccd.linking." + key + " must be a positive duration");
        }
    }
}
