package uk.gov.hmcts.reform.deedpoll.ccd;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * How long a create waits for its own record's CCD link: {@code deedpoll.ccd.linking.on-create} (plan 20261201).
 *
 * <p><strong>No switch of its own.</strong> {@link CcdLinkOnCreate} does anything only while
 * {@code deedpoll.ccd.linking.sweep.enabled} is true, the switch the case list and the timer obey.
 *
 * @param maxWait       how long {@code POST /caseworker/cases} waits for the link before answering anyway. Admin's
 *                      client gives the create 10 seconds in all, so this stays well inside that; the link carries on
 *                      after the answer, and what it does not finish the timer takes. At most the sweep's
 *                      {@code max-duration}, or start-up fails
 * @param maxConcurrent how many creates' links may be in flight on one pod at once. A create beyond it links nothing
 *                      itself and is left to the timer, so a stalled CCD cannot accumulate threads
 */
@ConfigurationProperties(prefix = "deedpoll.ccd.linking.on-create")
public record CcdLinkOnCreateProperties(Duration maxWait, int maxConcurrent) {

    public CcdLinkOnCreateProperties {
        if (maxWait == null || maxWait.isNegative() || maxWait.isZero()) {
            throw new IllegalArgumentException("deedpoll.ccd.linking.on-create.max-wait must be a positive duration");
        }
        if (maxConcurrent < 1) {
            throw new IllegalArgumentException("deedpoll.ccd.linking.on-create.max-concurrent must be at least 1");
        }
    }
}
