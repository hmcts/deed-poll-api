package uk.gov.hmcts.reform.deedpoll.ccd;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Whether this service links records to CCD at all, and how much one sweep may do:
 * {@code deedpoll.ccd.linking.sweep} (plan 02b, decisions 3 and 4). {@code enabled} is the one switch for all three
 * triggers (plan 20261201): the case list request, the link after a create ({@link CcdLinkOnCreate}) and the timer
 * ({@link CcdLinkingTimer}, which exists as a bean only while it is true).
 *
 * <p><strong>Off by default, and switching it on is part of onboarding.</strong> Until the case type, the system
 * user and the S2S secret exist, every attempt fails before submission, and an enabled sweep would spend each
 * record's {@code max-attempts} on those triggers and leave the whole table {@code NeedsRepair}.
 *
 * @param enabled             whether anything in this package is called at all
 * @param maxRecords          how many records one sweep may link: each is a conversation with IDAM, S2S and CCD
 *                            that the case list request waits for
 * @param maxReconciliations  how many outstanding attempts one sweep may read, after it has linked
 * @param maxDuration         how long one sweep may run before it starts nothing more: the counts bound the calls,
 *                            and this bounds a CCD or IDAM that answers every one of them slowly but in time
 */
@ConfigurationProperties(prefix = "deedpoll.ccd.linking.sweep")
public record CcdLinkingSweepProperties(boolean enabled, int maxRecords, int maxReconciliations,
                                        Duration maxDuration) {

    public CcdLinkingSweepProperties {
        if (maxRecords < 1) {
            throw new IllegalArgumentException("deedpoll.ccd.linking.sweep.max-records must be at least 1");
        }
        if (maxReconciliations < 1) {
            throw new IllegalArgumentException("deedpoll.ccd.linking.sweep.max-reconciliations must be at least 1");
        }
        if (maxDuration == null || maxDuration.isNegative() || maxDuration.isZero()) {
            throw new IllegalArgumentException("deedpoll.ccd.linking.sweep.max-duration must be positive");
        }
    }
}
