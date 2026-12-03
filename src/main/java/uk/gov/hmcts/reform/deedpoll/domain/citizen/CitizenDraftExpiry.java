package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;

/**
 * Deletes citizens' drafts whose {@code expires_at} has passed (plan decision 7). Expiry is a security control: reads
 * already refuse an expired draft, and this makes the refusal permanent.
 *
 * <p>One batch per commit ({@code FOR UPDATE SKIP LOCKED}), so two runs never delete one row twice, and a run stops
 * after a bounded number of batches. On by default; {@code deedpoll.citizen.draft-expiry.enabled=false} switches it
 * off. It logs counts only, and a WARN names the count when drafts more than 24 hours past expiry remain.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "deedpoll.citizen.draft-expiry.enabled", havingValue = "true", matchIfMissing = true)
public class CitizenDraftExpiry {

    private static final Logger LOG = LoggerFactory.getLogger(CitizenDraftExpiry.class);

    /** The most batches one run takes, so a large backlog cannot hold the scheduler's thread. */
    static final int MAX_BATCHES_PER_RUN = 50;

    /** A draft this many hours past its expiry and still stored means the sweep is not keeping up. */
    static final int OVERDUE_HOURS = 24;

    private final CitizenApplicationRepository drafts;
    private final TransactionTemplate transaction;
    private final int batchSize;

    public CitizenDraftExpiry(CitizenApplicationRepository drafts, PlatformTransactionManager transactions,
                              @Value("${deedpoll.citizen.draft-expiry.batch-size:100}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("deedpoll.citizen.draft-expiry.batch-size must be at least 1");
        }
        this.drafts = drafts;
        this.transaction = new TransactionTemplate(transactions);
        this.batchSize = batchSize;
    }

    /**
     * One run: batches until one comes back short or the run's limit is reached. Never throws: a failure is one WARN
     * naming the exception class, and the next run tries again.
     *
     * @return how many drafts were deleted
     */
    @Scheduled(fixedDelayString = "${deedpoll.citizen.draft-expiry.interval:PT15M}",
        initialDelayString = "${deedpoll.citizen.draft-expiry.interval:PT15M}")
    public int run() {
        int deleted = 0;
        try {
            for (int batch = 0; batch < MAX_BATCHES_PER_RUN; batch++) {
                Integer removed = transaction.execute(status -> drafts.deleteExpired(batchSize));
                int count = removed == null ? 0 : removed;
                deleted += count;
                if (count < batchSize) {
                    break;
                }
            }
            int overdue = drafts.countOverdue(OVERDUE_HOURS);
            if (overdue > 0) {
                LOG.warn("{} citizen drafts are more than {} hours past their expiry and remain", overdue,
                    OVERDUE_HOURS);
            }
        } catch (RuntimeException e) {
            LOG.warn("Citizen draft expiry failed: {}", e.getClass().getName());
        }
        if (deleted > 0) {
            LOG.info("Citizen draft expiry deleted {} drafts", deleted);
        }
        return deleted;
    }
}
