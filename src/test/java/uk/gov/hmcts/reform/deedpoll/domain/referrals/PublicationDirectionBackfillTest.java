package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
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
 * V54's backfill, run on real Postgres over a seeded set of cases, against {@link PublicationDirection} for each.
 * The same run holds a case a deletion request names, whose UPDATE V49's deferred trigger would refuse at commit.
 */
@Tag("requires-docker")
@Testcontainers
class PublicationDirectionBackfillTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final LocalDateTime BASE = LocalDateTime.of(2026, 3, 1, 9, 0);

    @Test
    void backfillMatchesTheJavaRuleAndSkipsAFencedCase() {
        String url = ContainerDatabase.awaitJdbcUrl(POSTGRES);
        var source = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(source).locations("classpath:db/migration").target("53").load().migrate();
        var jdbc = new JdbcTemplate(source);

        Random random = new Random(54);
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
        }
        // A tie on the date between ids that differ in their top bit: Postgres orders them unsigned.
        String tie = "case-tie";
        jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\") VALUES (?, now())", tie);
        List<PublicationDirection.Referral> tied = List.of(
            insert(jdbc, tie, UUID.fromString("00000000-0000-0000-0000-000000000001"), ReferralState.Decided,
                BASE, false),
            insert(jdbc, tie, UUID.fromString("80000000-0000-0000-0000-000000000001"), ReferralState.Closed,
                BASE, true));
        seeded.put(tie, tied);
        // A fenced case that would read true.
        String fenced = "case-fenced";
        jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\") VALUES (?, now())", fenced);
        insert(jdbc, fenced, UUID.randomUUID(), ReferralState.Decided, BASE, true);
        jdbc.update("""
            INSERT INTO deedpoll_deletion_request (id, case_id, idempotency_key, reason, note, fingerprint,
                expected_last_changed_on, requested_by_subject, requested_by_name, requested_at, status,
                restorable_until)
            VALUES (gen_random_uuid(), ?, gen_random_uuid(), 'DUPLICATE', 'a duplicate application', repeat('a', 64),
                now(), 'subject', 'Name', now(), 'Pending', now() + interval '14 days')
            """, fenced);

        var upgrade = Flyway.configure().dataSource(source).locations("classpath:db/migration").load();
        assertThat(upgrade.migrate().migrationsExecuted).isGreaterThanOrEqualTo(1);
        upgrade.validate();

        int trues = 0;
        for (var entry : seeded.entrySet()) {
            boolean expected = PublicationDirection.of(entry.getValue());
            Boolean actual = jdbc.queryForObject(
                "SELECT \"publicationChangesDirected\" FROM deedpoll_deedpoll WHERE id = ?", Boolean.class,
                entry.getKey());
            assertThat(actual).as(entry.getKey()).isEqualTo(expected);
            trues += expected ? 1 : 0;
        }
        assertThat(trues).as("the seed exercises both answers").isBetween(10, 190);
        assertThat(jdbc.queryForObject(
            "SELECT \"publicationChangesDirected\" FROM deedpoll_deedpoll WHERE id = ?", Boolean.class, fenced))
            .as("a fenced case is skipped").isFalse();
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
