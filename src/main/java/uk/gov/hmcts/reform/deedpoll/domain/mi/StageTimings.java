package uk.gov.hmcts.reform.deedpoll.domain.mi;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.repository.ManagementInformationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.ManagementInformationRepository.StageTimingRow;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * How long each K2 step usually takes, for the citizen's dashboard (plan 20261214-citizen-4a, decisions 1 to 3): the
 * median, in calendar days, of the intervals that ended in the last 90 days ({@code Europe/London}), fenced cases and
 * negative intervals left out as K2 leaves them out, migrated cases included. An internal aggregate with no endpoint:
 * only the citizen view model reads it, and <strong>nothing publishes the count</strong>, which is the court's
 * throughput; it only decides whether a median means enough to be shown ({@link CitizenTimingProperties}).
 *
 * <p>Cached per pod for an hour, with no lock held across the query: concurrent first readers may each compute once,
 * but once a value (or a failure) is cached only one thread at a time recomputes it, and the others read the expired
 * value meanwhile, so a slow or timing-out query is not repeated by every request that arrives while it runs. The
 * query runs in its own read-only transaction, bounded by {@link MiStatementTimeout}, so a failure cannot mark a
 * caller's transaction rollback-only. <strong>A failure is never thrown</strong>: it reads as no figures, with one
 * WARN naming the exception class only, and is cached for a minute.
 */
@Component
@EnableConfigurationProperties(CitizenTimingProperties.class)
public class StageTimings {

    public static final ZoneId LONDON = ZoneId.of("Europe/London");
    static final int WINDOW_DAYS = 90;
    static final Duration FRESH_FOR = Duration.ofHours(1);
    static final Duration FAILURE_FRESH_FOR = Duration.ofMinutes(1);

    private static final Logger LOG = LoggerFactory.getLogger(StageTimings.class);

    private final ManagementInformationRepository repository;
    private final MiStatementTimeout timeout;
    private final TransactionTemplate transaction;
    private final int minIntervals;
    private final Clock clock;

    // An AtomicReference rather than a volatile field (Sonar S3077); Cached is immutable either way.
    private final AtomicReference<Cached> cached = new AtomicReference<>();
    private final AtomicBoolean recomputing = new AtomicBoolean();

    @Autowired
    public StageTimings(ManagementInformationRepository repository, MiStatementTimeout timeout,
                        PlatformTransactionManager transactions, CitizenTimingProperties properties) {
        this(repository, timeout, transactions, properties, Clock.systemUTC());
    }

    StageTimings(ManagementInformationRepository repository, MiStatementTimeout timeout,
                 PlatformTransactionManager transactions, CitizenTimingProperties properties, Clock clock) {
        this.repository = repository;
        this.timeout = timeout;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setReadOnly(true);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.minIntervals = properties.minIntervals();
        this.clock = clock;
    }

    /**
     * The step's median in days, when at least the threshold's intervals ended in the window and a median exists.
     */
    public Optional<Double> medianDays(StageInterval interval) {
        return Optional.ofNullable(medians().get(interval));
    }

    /**
     * Today in {@code Europe/London}, by the same clock the figures are computed with.
     */
    public LocalDate today() {
        return LocalDate.now(clock.withZone(LONDON));
    }

    private Map<StageInterval, Double> medians() {
        Instant now = clock.instant();
        Cached current = cached.get();
        if (current != null && now.isBefore(current.expiresAt())) {
            return current.medians();
        }
        if (current == null) {
            return store(compute(now));
        }
        if (!recomputing.compareAndSet(false, true)) {
            return current.medians();
        }
        try {
            return store(compute(now));
        } finally {
            recomputing.set(false);
        }
    }

    private Map<StageInterval, Double> store(Cached computed) {
        cached.set(computed);
        return computed.medians();
    }

    private Cached compute(Instant now) {
        try {
            LocalDate today = LocalDate.ofInstant(now, LONDON);
            List<StageTimingRow> rows = transaction.execute(status -> {
                timeout.apply();
                return repository.stageTimings(today.minusDays(WINDOW_DAYS), today);
            });
            Map<StageInterval, Double> medians = new EnumMap<>(StageInterval.class);
            for (StageTimingRow row : rows) {
                if (row.count() >= minIntervals && row.medianDays() != null) {
                    medians.put(row.interval(), row.medianDays());
                }
            }
            return new Cached(Collections.unmodifiableMap(medians), now.plus(FRESH_FOR));
        } catch (RuntimeException failure) {
            LOG.warn("Citizen step timings could not be computed: {}", failure.getClass().getName());
            // From when it failed, not when it started: a query that ran to MI_STATEMENT_TIMEOUT (which may be over a
            // minute) would otherwise be cached already expired, and the next list would run it again at once.
            return new Cached(Map.of(), clock.instant().plus(FAILURE_FRESH_FOR));
        }
    }

    private record Cached(Map<StageInterval, Double> medians, Instant expiresAt) {
    }
}
