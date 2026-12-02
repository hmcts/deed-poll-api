package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Puts every live case's {@code publicationChangesDirected} back in step with the referral table, once, when this
 * service starts.
 *
 * <p><strong>Why it exists:</strong> V54 backfills the column once, but writers that predate it keep changing
 * referrals without maintaining it. The PR preview migrates AAT's database while AAT's own pods are still the old
 * api, and a rolling deploy runs old and new pods side by side. A direction recorded or withdrawn by an old pod
 * leaves the flag stale, and V54 never runs again. So each new pod recomputes the whole column from the referral table
 * when it is ready: true <em>and</em> false, only the rows that differ, skipping fenced cases (V49's deferred trigger
 * would refuse their UPDATE at commit, and a fenced case is gone to every reader).
 *
 * <p>{@link #SQL} is the same rule as {@link PublicationDirection#of} and V54: latest {@code Decided} or
 * {@code Closed} referral by {@code decisionDate} (NULL oldest), ties by the greater id, true only when its answer is
 * true. {@code PublicationDirectionReconciliationTest} holds the SQL and the Java rule together.
 *
 * <p>It is idempotent and best effort: a failure is one WARN naming the exception class and never stops the service,
 * because the per-transition recompute in {@link ReferralService} still keeps every case written from now on right.
 */
@Slf4j
@Component
public class PublicationDirectionReconciliation {

    /** Recomputes every live case's flag and writes only the rows whose stored value differs. */
    public static final String SQL = """
        UPDATE "deedpoll_deedpoll" d
           SET "publicationChangesDirected" = c.directed
          FROM (SELECT dp."id",
                       COALESCE((SELECT r."changesToStandardPublication" IS TRUE
                                   FROM "deedpoll_referral" r
                                  WHERE r."deedPollId" = dp."id"
                                    AND r."state" IN ('Decided', 'Closed')
                                  ORDER BY r."decisionDate" DESC NULLS LAST, r."id" DESC
                                  LIMIT 1), false) AS directed
                  FROM "deedpoll_deedpoll" dp) c
         WHERE c."id" = d."id"
           AND d."publicationChangesDirected" IS DISTINCT FROM c.directed
           AND NOT EXISTS (SELECT 1 FROM deedpoll_deletion_request fence WHERE fence.case_id = d.id)
        """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    public PublicationDirectionReconciliation(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactions);
    }

    /**
     * Runs {@link #reconcile} when the context is ready, never throwing into the startup.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        try {
            int corrected = reconcile();
            if (corrected > 0) {
                log.info("Corrected the Gazette publication-direction flag on {} cases", corrected);
            }
        } catch (RuntimeException failure) {
            log.warn("The Gazette publication-direction reconciliation failed ({})", failure.getClass().getName());
        }
    }

    /**
     * Recomputes the column in one transaction of its own.
     *
     * @return how many cases' stored value was wrong and was corrected
     */
    public int reconcile() {
        Integer corrected = transaction.execute(status -> jdbc.update(SQL));
        return corrected == null ? 0 : corrected;
    }
}
