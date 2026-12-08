package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.entity.AuditClock;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;

/**
 * Deletes the stored Gazette workbooks whose period (ADR-0013) has ended, a bounded batch per run in its own short
 * commit. Runs whether or not {@code GAZETTE_ENABLED} is true, like {@link GazetteRecovery}, and logs counts only.
 * A read refuses an expired row whether or not this has reached it, so a late run costs disk, never correctness.
 */
@Slf4j
@Service
public class GazetteFileExpiry {
    private final GazetteRequestRepository requests;
    private final TransactionTemplate commit;
    private final int batchSize;

    public GazetteFileExpiry(GazetteRequestRepository requests, PlatformTransactionManager transactions,
                             @Value("${deedpoll.gazette.file-expiry.batch-size:50}") int batchSize) {
        if (batchSize < 1 || batchSize > 1000) {
            throw new IllegalStateException("deedpoll.gazette.file-expiry.batch-size must be between 1 and 1000");
        }
        this.requests = requests;
        this.commit = new TransactionTemplate(transactions);
        this.batchSize = batchSize;
    }

    /** One bounded run; returns how many rows it deleted. Never throws into the scheduler. */
    public int run() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Gazette file expiry requires its own commit");
        }
        try {
            Integer deleted = commit.execute(status -> requests.deleteExpiredContent(AuditClock.now(), batchSize));
            int count = deleted == null ? 0 : deleted;
            if (count > 0) {
                log.info("Gazette file expiry deleted {} stored spreadsheets", count);
            }
            return count;
        } catch (RuntimeException unavailable) {
            log.warn("Gazette file expiry unconfirmed ({}); retained for a later run",
                unavailable.getClass().getSimpleName());
            return 0;
        }
    }
}
