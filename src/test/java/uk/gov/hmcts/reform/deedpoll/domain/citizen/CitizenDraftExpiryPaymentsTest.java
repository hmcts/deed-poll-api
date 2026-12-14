package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayClient;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayProperties;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Money taken never loses its draft (plan 20261208, decision 9): draft expiry against PostgreSQL, with a GOV.UK Pay
 * stub for the refresh of abandoned payments.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@ActiveProfiles("test")
class CitizenDraftExpiryPaymentsTest extends AbstractPostgresContainerTest {

    private static final WireMockServer PAY = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    private static final String OWNER = "expiry-payment-citizen";

    static {
        PAY.start();
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CitizenApplicationRepository drafts;
    @Autowired
    private CitizenPaymentRepository paymentRows;
    @Autowired
    private AuditTrail audit;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private ExpiredDraftPayments noKey;

    @AfterAll
    static void stop() {
        PAY.stop();
    }

    @BeforeEach
    @AfterEach
    void clean() {
        PAY.resetAll();
        jdbc.update("DELETE FROM deedpoll_citizen_payment");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
    }

    private UUID draft(String expiresIn, boolean submitted) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO deedpoll_citizen_application (id, owner_uid, expires_at, submitted_at) "
            + "VALUES (?, ?, now() + ?::interval, CASE WHEN ? THEN now() END)", id, OWNER, expiresIn, submitted);
        return id;
    }

    private UUID expired() {
        return draft("-1 minute", false);
    }

    private String payment(UUID draft, String status) {
        String paymentId = "creating".equals(status) || "not_created".equals(status) ? null
            : "pay-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, reference, govuk_payment_id, "
                + "amount_pence, status, updated_at) VALUES (?, ?, ?, ?, ?, 4200, ?, now() - interval '1 hour')",
            UUID.randomUUID(), OWNER, draft, "DP-" + UUID.randomUUID(), paymentId, status);
        return paymentId;
    }

    private boolean stored(UUID draft) {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_application WHERE id = ?", Integer.class,
            draft) == 1;
    }

    private int run(ExpiredDraftPayments payments) {
        return new CitizenDraftExpiry(drafts, audit, payments, transactions, 10).run();
    }

    private ExpiredDraftPayments withKey() {
        GovUkPayClient client = new GovUkPayClient(new GovUkPayProperties(PAY.baseUrl(), "api_test_not-a-key",
            "", Duration.ofSeconds(1), Duration.ofSeconds(1)));
        return new ExpiredDraftPayments(paymentRows, client);
    }

    private void answer(String paymentId, String status, boolean finished) {
        String reference = jdbc.queryForObject(
            "SELECT reference FROM deedpoll_citizen_payment WHERE govuk_payment_id = ?", String.class, paymentId);
        PAY.stubFor(get(urlPathEqualTo("/v1/payments/" + paymentId)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json").withBody("""
                {"payment_id": "%s", "amount": 4200, "reference": "%s",
                 "state": {"status": "%s", "finished": %s}}
                """.formatted(paymentId, reference, status, finished))));
    }

    @ParameterizedTest(name = "a payment last seen {0} keeps its expired draft")
    @ValueSource(strings = {"success", "creating", "created", "started", "submitted", "capturable", "unknown"})
    void heldDraftsAreKept(String status) {
        UUID draft = expired();
        payment(draft, status);

        assertThat(run(noKey)).isZero();

        assertThat(stored(draft)).isTrue();
        assertThat(drafts.countOverdue(0)).as("a kept draft is not the sweep falling behind").isZero();
    }

    @ParameterizedTest(name = "a payment that ended {0} does not keep its expired draft")
    @ValueSource(strings = {"not_created", "failed", "cancelled", "error"})
    void unpaidDraftsGo(String status) {
        UUID draft = expired();
        payment(draft, status);

        assertThat(run(noKey)).isEqualTo(1);

        assertThat(stored(draft)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_payment", Integer.class))
            .as("the payment row outlives its draft").isEqualTo(1);
    }

    @Test
    @DisplayName("one paid draft keeps it even beside a later failed payment, and is counted for the WARN")
    void anyHeldPaymentKeepsTheDraft() {
        UUID draft = expired();
        payment(draft, "failed");
        payment(draft, "success");
        UUID unpaid = expired();

        run(noKey);

        assertThat(stored(draft)).isTrue();
        assertThat(stored(unpaid)).isFalse();
        assertThat(drafts.countPaidExpired()).isEqualTo(1);
    }

    @Test
    @DisplayName("a submitted draft goes at expiry whatever its payment: the payment paid for its case")
    void submittedDraftsGo() {
        UUID draft = draft("-1 minute", true);
        payment(draft, "success");

        assertThat(run(noKey)).isEqualTo(1);

        assertThat(drafts.countPaidExpired()).isZero();
    }

    @Test
    @DisplayName("a payment is another citizen's only if its owner matches: it never keeps someone else's draft")
    void anotherOwnersPaymentKeepsNothing() {
        UUID draft = expired();
        jdbc.update("INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, reference, govuk_payment_id, "
            + "amount_pence, status) VALUES (?, 'someone-else', ?, 'DP-other', 'pay-other', 4200, 'success')",
            UUID.randomUUID(), draft);

        assertThat(run(noKey)).isEqualTo(1);
        assertThat(drafts.countPaidExpired()).as("another owner's payment is not counted for the WARN").isZero();
    }

    @Test
    @DisplayName("without a key nothing is asked, and an abandoned payment keeps its draft")
    void noKeyAsksNothing() {
        UUID draft = expired();
        payment(draft, "created");

        assertThat(noKey.refresh()).isZero();
        run(noKey);

        assertThat(stored(draft)).isTrue();
        assertThat(PAY.findAll(anyRequestedFor(anyUrl()))).isEmpty();
    }

    @Test
    @DisplayName("an abandoned payment GOV.UK Pay now reports failed frees its draft in the same run")
    void refreshFreesAnAbandonedDraft() {
        UUID abandoned = expired();
        String failed = payment(abandoned, "created");
        answer(failed, "failed", true);
        UUID paying = expired();
        String stillPaying = payment(paying, "started");
        answer(stillPaying, "submitted", false);
        UUID paid = expired();
        String success = payment(paid, "started");
        answer(success, "success", true);

        assertThat(run(withKey())).isEqualTo(1);

        assertThat(stored(abandoned)).isFalse();
        assertThat(stored(paying)).isTrue();
        assertThat(stored(paid)).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM deedpoll_citizen_payment WHERE govuk_payment_id = ?",
            String.class, success)).isEqualTo("success");
        assertThat(drafts.countPaidExpired()).isEqualTo(1);
    }

    @Test
    @DisplayName("GOV.UK Pay unreachable keeps every draft and stops the refresh at the first failure")
    void unreachableKeepsEverything() {
        UUID one = expired();
        payment(one, "created");
        UUID two = expired();
        payment(two, "created");
        PAY.stubFor(get(anyUrl()).willReturn(aResponse().withStatus(503)));

        assertThat(run(withKey())).isZero();

        assertThat(stored(one)).isTrue();
        assertThat(stored(two)).isTrue();
        assertThat(PAY.findAll(anyRequestedFor(anyUrl()))).hasSize(1);
    }

    @Test
    @DisplayName("a payment GOV.UK Pay keeps failing on does not hold the queue: the next run asks the next")
    void failingPaymentDoesNotHoldTheQueue() {
        UUID stuck = expired();
        String failing = payment(stuck, "created");
        UUID abandoned = expired();
        String failed = payment(abandoned, "created");
        PAY.stubFor(get(urlPathEqualTo("/v1/payments/" + failing)).willReturn(aResponse().withStatus(503)));
        answer(failed, "failed", true);
        jdbc.update("UPDATE deedpoll_citizen_payment SET updated_at = now() - interval '2 hours' "
            + "WHERE govuk_payment_id = ?", failing);

        run(withKey());
        assertThat(stored(abandoned)).isTrue();
        run(withKey());

        assertThat(stored(stuck)).isTrue();
        assertThat(stored(abandoned)).isFalse();
    }

    @Test
    @DisplayName("an answer for another payment is not recorded")
    void anotherPaymentsAnswerIsIgnored() {
        UUID draft = expired();
        String paymentId = payment(draft, "created");
        PAY.stubFor(get(urlPathEqualTo("/v1/payments/" + paymentId)).willReturn(aResponse().withStatus(200)
            .withHeader("Content-Type", "application/json").withBody("""
                {"payment_id": "%s", "amount": 4200, "reference": "DP-not-this-one",
                 "state": {"status": "failed", "finished": true}}
                """.formatted(paymentId))));

        run(withKey());

        assertThat(stored(draft)).isTrue();
    }

    @Test
    @DisplayName("a claim left creating by a stopped pod does not keep its expired draft for ever")
    void staleClaimFreesItsDraft() {
        UUID draft = expired();
        jdbc.update("INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, reference, amount_pence, status, "
                + "created_at) VALUES (?, ?, ?, ?, 4200, 'creating', now() - interval '1 hour')",
            UUID.randomUUID(), OWNER, draft, "DP-" + UUID.randomUUID());

        assertThat(run(noKey)).isEqualTo(1);

        assertThat(stored(draft)).isFalse();
    }

    @Test
    @DisplayName("payments that keep answering 404 move to the back, so the others are still asked about")
    void unusableAnswersDoNotHoldTheQueue() {
        for (int i = 0; i < ExpiredDraftPayments.REFRESH_PER_RUN; i++) {
            String gone = payment(expired(), "created");
            jdbc.update("UPDATE deedpoll_citizen_payment SET updated_at = now() - interval '2 hours' "
                + "WHERE govuk_payment_id = ?", gone);
        }
        PAY.stubFor(get(anyUrl()).atPriority(10).willReturn(aResponse().withStatus(404)));
        UUID abandoned = expired();
        answer(payment(abandoned, "created"), "failed", true);

        run(withKey());
        assertThat(stored(abandoned)).as("the first run asks only the 25 that answer 404").isTrue();
        run(withKey());

        assertThat(stored(abandoned)).isFalse();
    }

    @Test
    @DisplayName("a claim is refused once the draft has been saved since the revision the start checked")
    void claimRefusedAfterASave() {
        UUID draft = draft("1 day", false);
        jdbc.update("UPDATE deedpoll_citizen_application SET revision = revision + 1 WHERE id = ?", draft);

        assertThat(paymentRows.claim(UUID.randomUUID(), OWNER, draft, 1, "DP-" + UUID.randomUUID(), 4200)).isFalse();
        assertThat(paymentRows.claim(UUID.randomUUID(), OWNER, draft, 2, "DP-" + UUID.randomUUID(), 4200)).isTrue();
    }

    @Test
    @DisplayName("a claim is refused while the draft holds a created payment that has not ended unpaid")
    void claimRefusedBesideALivePayment() {
        UUID draft = draft("1 day", false);
        payment(draft, "created");

        assertThat(paymentRows.claim(UUID.randomUUID(), OWNER, draft, 1, "DP-" + UUID.randomUUID(), 4200)).isFalse();

        jdbc.update("UPDATE deedpoll_citizen_payment SET status = 'failed' WHERE draft_id = ?", draft);
        assertThat(paymentRows.claim(UUID.randomUUID(), OWNER, draft, 1, "DP-" + UUID.randomUUID(), 4200)).isTrue();
        assertThat(paymentRows.claim(UUID.randomUUID(), OWNER, draft, 1, "DP-" + UUID.randomUUID(), 4200))
            .as("one claim in flight per draft").isFalse();
    }

    @Test
    @DisplayName("V65's index refuses a second claim in flight for one draft, whatever the claim's own condition")
    void indexRefusesASecondClaim() {
        UUID draft = draft("1 day", false);
        payment(draft, "creating");

        assertThatThrownBy(() -> payment(draft, "creating")).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, "
                + "reference, govuk_payment_id, amount_pence, status) VALUES (?, ?, ?, 'DP-x', 'pay-x', 4200, "
                + "'creating')", UUID.randomUUID(), OWNER, UUID.randomUUID()))
            .as("a claim never holds a GOV.UK Pay id").isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("two starts at once for one draft claim exactly one create")
    void concurrentClaimsTakeOne() throws Exception {
        UUID draft = draft("1 day", false);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            Callable<Boolean> claim = () -> {
                barrier.await();
                return paymentRows.claim(UUID.randomUUID(), OWNER, draft, 1, "DP-" + UUID.randomUUID(), 4200);
            };
            int claimed = 0;
            for (Future<Boolean> result : pool.invokeAll(List.of(claim, claim))) {
                claimed += result.get() ? 1 : 0;
            }
            assertThat(claimed).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @ParameterizedTest(name = "a claim is refused for {0}")
    @ValueSource(strings = {"an expired draft", "a submitted draft", "another citizen's draft", "an unknown draft"})
    void claimRefusedForAGoneDraft(String which) {
        UUID draft = switch (which) {
            case "an expired draft" -> expired();
            case "a submitted draft" -> draft("1 day", true);
            case "another citizen's draft" -> {
                UUID id = UUID.randomUUID();
                jdbc.update("INSERT INTO deedpoll_citizen_application (id, owner_uid, expires_at) "
                    + "VALUES (?, 'someone-else', now() + interval '1 day')", id);
                yield id;
            }
            default -> UUID.randomUUID();
        };

        assertThat(paymentRows.claim(UUID.randomUUID(), OWNER, draft, 1, "DP-" + UUID.randomUUID(), 4200)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_payment", Integer.class)).isZero();
    }

    @ParameterizedTest(name = "a claim waits for a concurrent {0} of its draft, then is refused")
    @ValueSource(strings = {"delete", "submit"})
    void claimWaitsForAConcurrentDeleteOrSubmit(String which) throws Exception {
        UUID draft = draft("1 day", false);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            final TransactionTemplate inTransaction = new TransactionTemplate(transactions);
            final Future<?> holder = pool.submit(() -> inTransaction.executeWithoutResult(status -> {
                if ("delete".equals(which)) {
                    assertThat(jdbc.update("DELETE FROM deedpoll_citizen_application WHERE id = ?", draft))
                        .isEqualTo(1);
                } else {
                    jdbc.update("UPDATE deedpoll_citizen_application SET submitted_at = now() WHERE id = ?", draft);
                }
                held.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }));
            assertThat(held.await(30, TimeUnit.SECONDS)).isTrue();
            final Future<Boolean> claim = pool.submit(
                () -> paymentRows.claim(UUID.randomUUID(), OWNER, draft, 1, "DP-" + UUID.randomUUID(), 4200));

            // Without the lock the claim reads the draft as it was before the uncommitted change and finishes at once.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!claim.isDone() && !claimIsWaitingOnALock()) {
                assertThat(System.nanoTime()).isLessThan(deadline);
                Thread.onSpinWait();
            }
            assertThat(claim.isDone()).as("the claim must wait for the draft's lock").isFalse();

            release.countDown();
            holder.get(30, TimeUnit.SECONDS);
            assertThat(claim.get(30, TimeUnit.SECONDS)).isFalse();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_payment", Integer.class)).isZero();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    private boolean claimIsWaitingOnALock() {
        Integer waiting = jdbc.queryForObject("""
            SELECT count(*) FROM pg_stat_activity
             WHERE wait_event_type = 'Lock' AND query LIKE '%INSERT INTO deedpoll_citizen_payment%'
            """, Integer.class);
        return waiting != null && waiting > 0;
    }

    @Test
    @DisplayName("expiry deletes only in a caller's transaction, so its lock and its re-check are one unit")
    void deleteExpiredNeedsATransaction() {
        expired();
        assertThatThrownBy(() -> drafts.deleteExpired(10))
            .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    @DisplayName("a claim in flight on a draft at its expiry keeps the draft, during the claim and after it commits")
    void claimInFlightAtExpiryKeepsTheDraft() throws Exception {
        UUID draft = draft("2 seconds", false);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            final TransactionTemplate inTransaction = new TransactionTemplate(transactions);
            final Future<?> claim = pool.submit(() -> inTransaction.executeWithoutResult(status -> {
                assertThat(paymentRows.claim(UUID.randomUUID(), OWNER, draft, 1, "DP-" + UUID.randomUUID(), 4200))
                    .isTrue();
                claimed.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }));
            assertThat(claimed.await(30, TimeUnit.SECONDS)).isTrue();
            // The claim's share lock refuses an UPDATE, so the draft expires by the clock rather than by a write.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (Boolean.FALSE.equals(jdbc.queryForObject(
                "SELECT expires_at <= now() FROM deedpoll_citizen_application WHERE id = ?", Boolean.class, draft))) {
                assertThat(System.nanoTime()).isLessThan(deadline);
                Thread.onSpinWait();
            }

            assertThat(run(noKey)).isZero();
            release.countDown();
            claim.get(30, TimeUnit.SECONDS);
            assertThat(run(noKey)).isZero();
            assertThat(stored(draft)).isTrue();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
}
