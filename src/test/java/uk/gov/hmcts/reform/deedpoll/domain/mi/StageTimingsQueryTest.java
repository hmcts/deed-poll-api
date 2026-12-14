package uk.gov.hmcts.reform.deedpoll.domain.mi;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.repository.ManagementInformationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.ManagementInformationRepository.StageTimingRow;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static uk.gov.hmcts.reform.deedpoll.domain.mi.MiFixtures.at;
import static uk.gov.hmcts.reform.deedpoll.domain.mi.StageInterval.RECEIVED_TO_READY_FOR_MASTER;

/**
 * The citizen's usual-step query against real Postgres (plan 20261214-citizen-4a, decision 1). Fixtures sit in 2192,
 * after every other MI test's years. The window is [2192-03-02, 2192-05-31]: 90 days before the last day, both
 * inclusive.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class StageTimingsQueryTest extends AbstractPostgresContainerTest {

    private static final LocalDate FROM = LocalDate.of(2192, 3, 2);
    private static final LocalDate TO = LocalDate.of(2192, 5, 31);

    @Autowired
    private ManagementInformationRepository repository;

    @Autowired
    private MiStatementTimeout timeout;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("counts both edges of the window, migrated cases, and neither fenced cases nor negative intervals")
    void windowFenceMigratedAndNegative() {
        rolledBack(() -> {
            MiFixtures fixtures = new MiFixtures(jdbc);
            // The first minute of the window's first day: 11 days. The last minute before it: not counted.
            fixtures.newCase().received(at(2192, 2, 20)).ready(at(2192, 3, 2)).insert();
            fixtures.newCase().received(at(2192, 2, 20)).ready(at(2192, 3, 1, 23, 59)).insert();
            // The last minute of the window's last day: 1 day. The first minute after it: not counted.
            fixtures.newCase().received(at(2192, 5, 30)).ready(at(2192, 5, 31, 23, 59)).insert();
            fixtures.newCase().received(at(2192, 5, 30)).ready(at(2192, 6, 1)).insert();
            // Fenced by a deletion request: 29 days, not counted.
            fence(fixtures.newCase().received(at(2192, 4, 1)).ready(at(2192, 4, 30)).insert());
            // Migrated: 3 days, counted (Steve, 2026-12-14: the figure covers all applications).
            fixtures.newCase().migrated().received(at(2192, 4, 1)).ready(at(2192, 4, 4)).insert();
            // Negative: excluded, as K2 excludes it.
            fixtures.newCase().received(at(2192, 4, 10)).ready(at(2192, 4, 5)).insert();

            List<StageTimingRow> rows = repository.stageTimings(FROM, TO);

            // {1, 3, 11}. With the fenced case the median would be 7; with the negative one, 2.
            assertThat(rows).extracting(StageTimingRow::interval).containsExactly(RECEIVED_TO_READY_FOR_MASTER);
            assertThat(rows.get(0).count()).isEqualTo(3);
            assertThat(rows.get(0).medianDays()).isCloseTo(3.0, within(1e-9));
        });
    }

    @Test
    @DisplayName("an interval whose only intervals are negative has a row with no median")
    void onlyNegativeHasNoMedian() {
        rolledBack(() -> {
            new MiFixtures(jdbc).newCase().signatureReceived(at(2192, 4, 10)).enroled(at(2192, 4, 5)).insert();

            List<StageTimingRow> rows = repository.stageTimings(FROM, TO);

            assertThat(rows).singleElement().satisfies(row -> {
                assertThat(row.interval()).isEqualTo(StageInterval.SIGNATURE_RECEIVED_TO_ENROLED);
                assertThat(row.count()).isZero();
                assertThat(row.medianDays()).isNull();
            });
        });
    }

    @Test
    @DisplayName("each interval is its own row, with its own count and median, from one case or several")
    void intervalsKeptApart() {
        rolledBack(() -> {
            MiFixtures fixtures = new MiFixtures(jdbc);
            // One case with both steps in the window: received to ready 2 days, signature to enrolled 10.
            fixtures.newCase().received(at(2192, 4, 1)).ready(at(2192, 4, 3))
                .signatureReceived(at(2192, 4, 10)).enroled(at(2192, 4, 20)).insert();
            // Enrolment only: 4 and 6 days.
            fixtures.newCase().signatureReceived(at(2192, 5, 1)).enroled(at(2192, 5, 5)).insert();
            fixtures.newCase().signatureReceived(at(2192, 5, 1)).enroled(at(2192, 5, 7)).insert();

            Map<StageInterval, StageTimingRow> rows = new EnumMap<>(StageInterval.class);
            repository.stageTimings(FROM, TO).forEach(row -> rows.put(row.interval(), row));

            assertThat(rows.get(RECEIVED_TO_READY_FOR_MASTER).count()).isEqualTo(1);
            assertThat(rows.get(RECEIVED_TO_READY_FOR_MASTER).medianDays()).isCloseTo(2.0, within(1e-9));
            // {4, 6, 10}: 6.
            assertThat(rows.get(StageInterval.SIGNATURE_RECEIVED_TO_ENROLED).count()).isEqualTo(3);
            assertThat(rows.get(StageInterval.SIGNATURE_RECEIVED_TO_ENROLED).medianDays())
                .isCloseTo(6.0, within(1e-9));
        });
    }

    @Test
    @DisplayName("the holder reads committed figures in its own transaction, under the MI statement timeout")
    void holderComputesInItsOwnTransaction() {
        List<String> ids = new ArrayList<>();
        MiFixtures fixtures = new MiFixtures(jdbc);
        try {
            ids.add(fixtures.newCase().received(at(2192, 5, 1)).ready(at(2192, 5, 5)).insert());
            ids.add(fixtures.newCase().received(at(2192, 5, 1)).ready(at(2192, 5, 8)).insert());
            Clock clock = Clock.fixed(Instant.parse("2192-05-31T12:00:00Z"), ZoneOffset.UTC);
            StageTimings timings = new StageTimings(repository, timeout, transactions,
                new CitizenTimingProperties(2), clock);

            // {4, 7}: 5.5. MiStatementTimeout is MANDATORY, so this also proves the read ran in a transaction.
            assertThat(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).hasValueSatisfying(
                median -> assertThat(median).isCloseTo(5.5, within(1e-9)));
        } finally {
            ids.forEach(id -> jdbc.update("DELETE FROM deedpoll_deedpoll WHERE id = ?", id));
        }
    }

    private void rolledBack(Runnable body) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            body.run();
            status.setRollbackOnly();
        });
    }

    private void fence(String caseId) {
        jdbc.update("""
            INSERT INTO deedpoll_deletion_request (id, case_id, idempotency_key, reason, note, fingerprint,
                expected_last_changed_on, requested_by_subject, requested_by_name, requested_at, restorable_until,
                status)
            VALUES (gen_random_uuid(), ?, gen_random_uuid(), 'DUPLICATE', 'Fixture fence', repeat('a', 64),
                    now(), 'dm-subject', 'Dee Manager', now(), now() + interval '14 days', 'Pending')
            """, caseId);
    }
}
