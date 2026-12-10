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
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntry;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;

import java.util.List;
import java.util.UUID;

/**
 * Deletes citizens' drafts whose {@code expires_at} has passed (plan decision 7). Expiry is a security control: reads
 * already refuse an expired draft, and this makes the refusal permanent.
 *
 * <p>One batch per commit ({@code FOR UPDATE SKIP LOCKED}), so two runs never delete one row twice, and a run stops
 * after a bounded number of batches. On by default; {@code deedpoll.citizen.draft-expiry.enabled=false} switches it
 * off. It logs counts only, and a WARN names the count when drafts more than 24 hours past expiry remain.
 *
 * <p><strong>Money taken never loses its draft</strong> (plan 20261208, decision 9): a draft whose payment is paid, or
 * not known to have ended unpaid, is not deleted. Each run first asks GOV.UK Pay about a bounded number of such
 * payments ({@link ExpiredDraftPayments#refresh}), so an abandoned payment's draft goes once GOV.UK Pay reports it
 * ended unpaid, and ends with one WARN naming how many expired drafts are kept with a successful payment, for the
 * operator query in {@code docs/CITIZEN-PAYMENT.md}.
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
    private final AuditTrail audit;
    private final ExpiredDraftPayments payments;
    private final TransactionTemplate transaction;
    private final int batchSize;

    public CitizenDraftExpiry(CitizenApplicationRepository drafts, AuditTrail audit, ExpiredDraftPayments payments,
                              PlatformTransactionManager transactions,
                              @Value("${deedpoll.citizen.draft-expiry.batch-size:100}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("deedpoll.citizen.draft-expiry.batch-size must be at least 1");
        }
        this.drafts = drafts;
        this.audit = audit;
        this.payments = payments;
        this.transaction = new TransactionTemplate(transactions);
        this.batchSize = batchSize;
    }

    /** One batch in the caller's transaction: the deletes and their audit events commit or roll back together. */
    private int expireBatch() {
        List<UUID> expired = drafts.deleteExpired(batchSize);
        for (UUID id : expired) {
            audit.record(AuditEntry.of(AuditAction.CITIZEN_DRAFT_EXPIRED, AuditActor.system(),
                CitizenDraftService.AUDIT_ENTITY, id.toString(), null), List.of());
        }
        return expired.size();
    }

    /** Asks about expired drafts' payments; a failure here must not stop unpaid drafts being deleted. */
    private void refreshPayments() {
        try {
            payments.refresh();
        } catch (RuntimeException e) {
            LOG.warn("Citizen draft expiry could not refresh payments: {}", e.getClass().getName());
        }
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
            refreshPayments();
            for (int batch = 0; batch < MAX_BATCHES_PER_RUN; batch++) {
                Integer removed = transaction.execute(status -> expireBatch());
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
            int paid = drafts.countPaidExpired();
            if (paid > 0) {
                LOG.warn("{} expired citizen drafts are kept because their payment succeeded and they were never "
                    + "submitted", paid);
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
