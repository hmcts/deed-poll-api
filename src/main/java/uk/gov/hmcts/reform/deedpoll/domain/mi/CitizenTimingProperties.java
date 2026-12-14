package uk.gov.hmcts.reform.deedpoll.domain.mi;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How many intervals a step's median needs before a citizen is told it (plan 20261214-citizen-4a, decision 2).
 * {@code minIntervals} is {@code CITIZEN_TIMING_MIN_INTERVALS}, default 20, 1 to 10000; anything else fails start-up.
 */
@ConfigurationProperties(prefix = "deedpoll.citizen.timing")
public record CitizenTimingProperties(Integer minIntervals) {

    public static final int MIN_INTERVALS = 20;
    public static final int LOWEST = 1;
    public static final int HIGHEST = 10_000;

    public CitizenTimingProperties {
        minIntervals = minIntervals == null ? MIN_INTERVALS : minIntervals;
        if (minIntervals < LOWEST || minIntervals > HIGHEST) {
            throw new IllegalArgumentException("deedpoll.citizen.timing.min-intervals must be from " + LOWEST + " to "
                + HIGHEST);
        }
    }
}
