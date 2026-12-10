package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import uk.gov.hmcts.reform.deedpoll.db.ContainerDatabase;
import uk.gov.hmcts.reform.deedpoll.entity.enums.ReferralState;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PublicationDirectionReconciliation} on real Postgres: every case is given the WRONG stored value, as a writer
 * that predates V54 would leave it, and one reconciliation must bring each back to {@link PublicationDirection}'s
 * answer, true and false alike, leave a fenced case alone, and change nothing on a second run.
 */
@Tag("requires-docker")
@Testcontainers
class PublicationDirectionReconciliationTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final LocalDateTime BASE = LocalDateTime.of(2026, 3, 1, 9, 0);

    @Test
    void correctsEveryStaleValueBothWaysSkipsAFencedCaseAndIsIdempotent() {
        String url = ContainerDatabase.awaitJdbcUrl(POSTGRES);
        var source = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(source).locations("classpath:db/migration").load().migrate();
        var jdbc = new JdbcTemplate(source);

        Random random = new Random(55);
        Map<String, List<PublicationDirection.Referral>> seeded = new HashMap<>();
        for (int i = 0; i < 200; i++) {
            String caseId = "case-" + i;
            jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\") VALUES (?, now())", caseId);
            List<PublicationDirection.Referral> referrals = new ArrayList<>();
            int count = random.nextInt(4);
            for (int j = 0; j < count; j++) {
                referrals.add(seedReferral(jdbc, caseId, random));
            }
            seeded.put(caseId, referrals);
            // The stale value an old writer leaves: the opposite of the rule's answer.
            jdbc.update("UPDATE deedpoll_deedpoll SET \"publicationChangesDirected\" = ? WHERE id = ?",
                !PublicationDirection.of(referrals), caseId);
        }
        String fenced = "case-fenced";
        jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\", \"publicationChangesDirected\") "
            + "VALUES (?, now(), true)", fenced);
        jdbc.update("""
            INSERT INTO deedpoll_deletion_request (id, case_id, idempotency_key, reason, note, fingerprint,
                expected_last_changed_on, requested_by_subject, requested_by_name, requested_at, status,
                restorable_until)
            VALUES (gen_random_uuid(), ?, gen_random_uuid(), 'DUPLICATE', 'a duplicate application', repeat('a', 64),
                now(), 'subject', 'Name', now(), 'Pending', now() + interval '14 days')
            """, fenced);

        var reconciliation = new PublicationDirectionReconciliation(jdbc, new DataSourceTransactionManager(source));
        int corrected = reconciliation.reconcile();

        int trues = 0;
        for (var entry : seeded.entrySet()) {
            boolean expected = PublicationDirection.of(entry.getValue());
            Boolean actual = jdbc.queryForObject(
                "SELECT \"publicationChangesDirected\" FROM deedpoll_deedpoll WHERE id = ?", Boolean.class,
                entry.getKey());
            assertThat(actual).as(entry.getKey()).isEqualTo(expected);
            trues += expected ? 1 : 0;
        }
        assertThat(corrected).as("every live case was stale").isEqualTo(seeded.size());
        assertThat(trues).as("the seed exercises both answers").isBetween(10, 190);
        assertThat(jdbc.queryForObject(
            "SELECT \"publicationChangesDirected\" FROM deedpoll_deedpoll WHERE id = ?", Boolean.class, fenced))
            .as("a fenced case is left alone").isTrue();
        assertThat(reconciliation.reconcile()).as("a second run changes nothing").isZero();
    }

    private static PublicationDirection.Referral seedReferral(JdbcTemplate jdbc, String caseId, Random random) {
        ReferralState state = ReferralState.values()[random.nextInt(ReferralState.values().length)];
        boolean directed = state == ReferralState.Decided || state == ReferralState.Closed;
        // Few distinct days so ties happen; some directed referrals have no date at all.
        LocalDateTime date = directed && random.nextInt(8) > 0 ? BASE.plusDays(random.nextInt(3)) : null;
        Boolean answer = directed ? new Boolean[] {true, false, null}[random.nextInt(3)] : null;
        return insert(jdbc, caseId, new UUID(random.nextLong(), random.nextLong()), state, date, answer);
    }

    private static PublicationDirection.Referral insert(JdbcTemplate jdbc, String caseId, UUID id,
                                                         ReferralState state, LocalDateTime date, Boolean answer) {
        jdbc.update("""
            INSERT INTO deedpoll_referral (id, "deedPollId", state, "decisionDate", "changesToStandardPublication",
                "modifiedOn")
            VALUES (?, ?, ?::"ReferralState", ?, ?, now())
            """, id, caseId, state.name(), date == null ? null : Timestamp.valueOf(date), answer);
        return new PublicationDirection.Referral(id, state, date, answer);
    }
}
