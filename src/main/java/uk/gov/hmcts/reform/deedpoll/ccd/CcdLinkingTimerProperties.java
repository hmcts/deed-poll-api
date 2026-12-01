package uk.gov.hmcts.reform.deedpoll.ccd;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * How often every pod runs the linking sweep on its own: {@code deedpoll.ccd.linking.timer} (plan 20261201).
 *
 * <p><strong>No switch of its own.</strong> The timer runs only while {@code deedpoll.ccd.linking.sweep.enabled} is
 * true, so the case list, the create and the timer cannot disagree about whether this environment links at all.
 * Every pod runs it: claims and leases already make concurrent sweeps safe.
 *
 * @param interval     the wait between the end of one run and the start of the next
 * @param initialDelay the wait after start-up before the first run
 */
@ConfigurationProperties(prefix = "deedpoll.ccd.linking.timer")
public record CcdLinkingTimerProperties(Duration interval, Duration initialDelay) {

    public CcdLinkingTimerProperties {
        requirePositive("interval", interval);
        if (initialDelay == null || initialDelay.isNegative()) {
            throw new IllegalArgumentException(
                "deedpoll.ccd.linking.timer.initial-delay must be zero or a positive duration");
        }
    }

    private static void requirePositive(String key, Duration value) {
        if (value == null || value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException("deedpoll.ccd.linking.timer." + key + " must be a positive duration");
        }
    }
}
