package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/** The draft expiry sweep, against PostgreSQL. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@ActiveProfiles("test")
class CitizenDraftExpiryTest extends AbstractPostgresContainerTest {

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CitizenApplicationRepository drafts;
    @Autowired
    private uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail audit;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private ExpiredDraftPayments payments;
    @Autowired
    private org.springframework.context.ApplicationContext context;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_citizen_application");
    }

    private void draft(String interval) {
        jdbc.update("INSERT INTO deedpoll_citizen_application (id, owner_uid, expires_at) "
            + "VALUES (?, 'expiry-citizen', now() + ?::interval)", UUID.randomUUID(), interval);
    }

    private int stored() {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_application", Integer.class);
    }

    @Test
    @DisplayName("it is on by default")
    void onByDefault() {
        assertThat(context.getBeansOfType(CitizenDraftExpiry.class)).hasSize(1);
    }

    @Test
    @DisplayName("it deletes only expired drafts, in batches")
    void deletesOnlyExpired() {
        for (int i = 0; i < 5; i++) {
            draft("-1 minute");
        }
        draft("1 hour");
        draft("1 second");

        int deleted = new CitizenDraftExpiry(drafts, audit, payments, transactions, 2).run();

        assertThat(deleted).isEqualTo(5);
        assertThat(stored()).isEqualTo(2);
        assertThat(new CitizenDraftExpiry(drafts, audit, payments, transactions, 2).run()).isZero();
        assertThat(stored()).isEqualTo(2);
    }

    @Test
    @DisplayName("two concurrent runs never delete one row twice")
    void concurrentRuns() throws Exception {
        for (int i = 0; i < 40; i++) {
            draft("-1 minute");
        }
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> run = () -> new CitizenDraftExpiry(drafts, audit, payments, transactions, 3).run();
            List<java.util.concurrent.Future<Integer>> results = pool.invokeAll(List.of(run, run));
            int total = 0;
            for (java.util.concurrent.Future<Integer> result : results) {
                total += result.get();
            }
            assertThat(total).isEqualTo(40);
            assertThat(stored()).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("it is absent when switched off")
    void offWhenSwitchedOff() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
            .withBean(CitizenApplicationRepository.class, () -> drafts)
            .withBean(uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail.class, () -> audit)
            .withBean(PlatformTransactionManager.class, () -> transactions)
            .withBean(ExpiredDraftPayments.class, () -> payments)
            .withUserConfiguration(CitizenDraftExpiry.class)
            .withPropertyValues("deedpoll.citizen.draft-expiry.enabled=false")
            .run(c -> assertThat(c).doesNotHaveBean(CitizenDraftExpiry.class));
    }

    @Test
    @DisplayName("each expired draft is audited once under the system actor, with no fields and no values")
    void expiryAudited() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO deedpoll_citizen_application (id, owner_uid, answers, expires_at) "
            + "VALUES (?, 'expiry-citizen', '{\"forename\":\"Ann\"}'::jsonb, now() - interval '1 minute')", id);

        assertThat(new CitizenDraftExpiry(drafts, audit, payments, transactions, 5).run()).isEqualTo(1);

        var events = jdbc.queryForList("SELECT action, actor_id, fields::text AS fields FROM deedpoll_audit_event "
            + "WHERE entity_id = ?", id.toString());
        assertThat(events).hasSize(1);
        assertThat(events.get(0)).containsEntry("action", "CITIZEN_DRAFT_EXPIRED").containsEntry("actor_id", null)
            .containsEntry("fields", "{}");
    }

    @Test
    @DisplayName("a payment refresh that fails does not stop expired, unpaid drafts being deleted")
    void failedRefreshStillExpires() {
        draft("-1 minute");
        ExpiredDraftPayments failing = new ExpiredDraftPayments(null, null) {
            @Override
            public int refresh() {
                throw new IllegalStateException("refresh failed");
            }
        };

        assertThat(new CitizenDraftExpiry(drafts, audit, failing, transactions, 5).run()).isEqualTo(1);
        assertThat(stored()).isZero();
    }
}
