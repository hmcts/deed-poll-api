package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.mi.StageTimings;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftRefusal;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftService;
import uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettingsService;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayClient;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayProperties;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.DeleteOutcome;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A draft that holds money is never deleted (plan 20261214, decision 5): the citizen's own delete through the full
 * chain, PostgreSQL and a GOV.UK Pay stub.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenDraftDeleteTest extends CitizenSubmitTestBase {

    private static final WireMockServer PAY = new WireMockServer(WireMockConfiguration.options().dynamicPort());
    private static final String KEY = "api_test_not-a-real-key-0123456789";

    static {
        PAY.start();
    }

    @Autowired
    private CitizenApplicationRepository drafts;
    @Autowired
    private CitizenPaymentRepository paymentRows;
    @Autowired
    private CitizenSubmissionRepository submissions;
    @Autowired
    private ProcessSettingsService settings;
    @Autowired
    private AuditTrail audit;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private PlatformTransactionManager transactions;
    @Autowired
    private StageTimings timings;
    @Autowired
    private CitizenDraftService service;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
        registry.add("deedpoll.govuk-pay.url", PAY::baseUrl);
        registry.add("deedpoll.govuk-pay.api-key", () -> KEY);
        registry.add("deedpoll.govuk-pay.connect-timeout", () -> "PT1S");
        registry.add("deedpoll.govuk-pay.read-timeout", () -> "PT1S");
    }

    @AfterAll
    static void stop() {
        PAY.stop();
    }

    @BeforeEach
    void clean() {
        PAY.resetAll();
        jdbc.update("DELETE FROM deedpoll_citizen_payment");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
    }

    private UUID draft() throws Exception {
        return createDraft(completeAnswers());
    }

    /** A payment row on the draft, last seen in this status; a GOV.UK Pay id unless it was never created. */
    private String payment(UUID draft, String status) {
        String paymentId = "creating".equals(status) || "not_created".equals(status) ? null
            : "pay-" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, reference, govuk_payment_id, "
                + "amount_pence, status) VALUES (?, ?, ?, ?, ?, 4200, ?)",
            UUID.randomUUID(), uid, draft, "DP-" + UUID.randomUUID(), paymentId, status);
        return paymentId;
    }

    private void answer(String paymentId, String reference, String status, boolean finished) {
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v1/payments/" + paymentId))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("""
                {"payment_id": "%s", "amount": 4200, "reference": "%s",
                 "state": {"status": "%s", "finished": %s}}
                """.formatted(paymentId, reference, status, finished))));
    }

    private void answer(String paymentId, String status, boolean finished) {
        answer(paymentId, reference(paymentId), status, finished);
    }

    private String reference(String paymentId) {
        return jdbc.queryForObject("SELECT reference FROM deedpoll_citizen_payment WHERE govuk_payment_id = ?",
            String.class, paymentId);
    }

    private String storedStatus(String paymentId) {
        return jdbc.queryForObject("SELECT status FROM deedpoll_citizen_payment WHERE govuk_payment_id = ?",
            String.class, paymentId);
    }

    /** The draft's current revision, which a payment claim must name (plan 20261213, #311). */
    private int revision(UUID draft) {
        return jdbc.queryForObject("SELECT revision FROM deedpoll_citizen_application WHERE id = ?", Integer.class,
            draft);
    }

    private boolean stored(UUID draft) {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_application WHERE id = ?", Integer.class,
            draft) == 1;
    }

    private int deletions(UUID draft) {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_audit_event WHERE action = 'CITIZEN_DRAFT_DELETED' "
            + "AND entity_id = ?", Integer.class, draft.toString());
    }

    private void deletes(UUID draft) throws Exception {
        mvc.perform(as(delete(PATH + "/" + draft))).andExpect(status().isNoContent());
        assertThat(stored(draft)).isFalse();
        assertThat(deletions(draft)).as("the delete is audited once").isEqualTo(1);
    }

    private void refused(UUID draft) throws Exception {
        mvc.perform(as(delete(PATH + "/" + draft))).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("HOLDS_PAYMENT"))
            .andExpect(jsonPath("$.error").value("This application has a payment and cannot be deleted"));
        assertThat(stored(draft)).isTrue();
        assertThat(deletions(draft)).as("nothing is audited on a refusal").isZero();
    }

    @Test
    @DisplayName("a draft with no payment deletes with 204, audited, and asks GOV.UK Pay nothing")
    void noPayment() throws Exception {
        UUID draft = draft();

        deletes(draft);

        assertThat(PAY.findAll(anyRequestedFor(anyUrl()))).isEmpty();
    }

    @ParameterizedTest(name = "a draft whose payment ended {0} deletes without asking GOV.UK Pay")
    @ValueSource(strings = {"not_created", "failed", "cancelled", "error"})
    void endedUnpaid(String status) throws Exception {
        UUID draft = draft();
        payment(draft, status);

        deletes(draft);

        assertThat(PAY.findAll(anyRequestedFor(anyUrl()))).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_citizen_payment", Integer.class))
            .as("the payment row outlives its draft").isEqualTo(1);
    }

    @Test
    @DisplayName("a stored created payment that GOV.UK Pay now reports failed deletes, and failed is recorded")
    void refreshedToFailed() throws Exception {
        UUID draft = draft();
        String paymentId = payment(draft, "created");
        answer(paymentId, "failed", true);

        deletes(draft);

        assertThat(storedStatus(paymentId)).isEqualTo("failed");
    }

    @Test
    @DisplayName("a payment GOV.UK Pay reports success is 409 HOLDS_PAYMENT, and success is recorded")
    void refreshedToSuccess() throws Exception {
        UUID draft = draft();
        String paymentId = payment(draft, "started");
        answer(paymentId, "success", true);

        refused(draft);

        assertThat(storedStatus(paymentId)).isEqualTo("success");
    }

    @Test
    @DisplayName("GOV.UK Pay unavailable is 409 and nothing changes")
    void unavailable() throws Exception {
        UUID draft = draft();
        String paymentId = payment(draft, "created");
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(anyUrl())
            .willReturn(aResponse().withStatus(503)));

        refused(draft);

        assertThat(storedStatus(paymentId)).isEqualTo("created");
    }

    @ParameterizedTest(name = "an answer for another payment ({0}) is not recorded, and the delete is 409")
    @ValueSource(strings = {"id", "reference"})
    void mismatchedAnswer(String which) throws Exception {
        UUID draft = draft();
        String paymentId = payment(draft, "created");
        PAY.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(urlPathEqualTo("/v1/payments/" + paymentId))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("""
                {"payment_id": "%s", "amount": 4200, "reference": "%s",
                 "state": {"status": "failed", "finished": true}}
                """.formatted("id".equals(which) ? "pay-another" : paymentId,
                "id".equals(which) ? reference(paymentId) : "DP-not-this-one"))));

        refused(draft);

        assertThat(storedStatus(paymentId)).isEqualTo("created");
    }

    @Test
    @DisplayName("a draft whose payment claim is in flight is 409, and GOV.UK Pay is not asked")
    void claimInFlight() throws Exception {
        UUID draft = draft();
        payment(draft, "creating");

        refused(draft);

        assertThat(PAY.findAll(anyRequestedFor(anyUrl()))).isEmpty();
    }

    @Test
    @DisplayName("a claim left creating by a stopped pod is abandoned first, so it does not hold the draft")
    void staleClaim() throws Exception {
        UUID draft = draft();
        jdbc.update("INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, reference, amount_pence, status, "
                + "created_at) VALUES (?, ?, ?, ?, 4200, 'creating', now() - interval '1 hour')",
            UUID.randomUUID(), uid, draft, "DP-" + UUID.randomUUID());

        deletes(draft);
    }

    @Test
    @DisplayName("another citizen's draft is 404 whatever its payment, and stays")
    void anotherCitizensDraft() throws Exception {
        UUID draft = draft();
        signIn("someone-else-" + UUID.randomUUID());

        mvc.perform(as(delete(PATH + "/" + draft))).andExpect(status().isNotFound());

        assertThat(stored(draft)).isTrue();
    }

    @Test
    @DisplayName("without a key an unfinished payment keeps its draft: 409, and nothing is asked")
    void noKey() throws Exception {
        UUID draft = draft();
        String paymentId = payment(draft, "created");
        answer(paymentId, "failed", true);
        CitizenDraftService keyless = serviceWith(paymentRows, new GovUkPayClient(new GovUkPayProperties(
            PAY.baseUrl(), "", "", Duration.ofSeconds(1), Duration.ofSeconds(1))));

        assertThatThrownBy(() -> keyless.delete(new CitizenCaller(uid), draft))
            .isInstanceOfSatisfying(CitizenDraftConflictError.class,
                refusal -> assertThat(refusal.refusal()).isEqualTo(CitizenDraftRefusal.HOLDS_PAYMENT));

        assertThat(stored(draft)).isTrue();
        assertThat(storedStatus(paymentId)).isEqualTo("created");
        assertThat(PAY.findAll(anyRequestedFor(anyUrl()))).isEmpty();
        assertThat(deletions(draft)).isZero();
    }

    @Test
    @DisplayName("a delete inside a transaction throws before anything is read or asked")
    void insideATransaction() throws Exception {
        UUID draft = draft();
        CitizenCaller caller = new CitizenCaller(uid);

        assertThatThrownBy(() -> new TransactionTemplate(transactions)
            .executeWithoutResult(status -> service.delete(caller, draft)))
            .isInstanceOf(IllegalStateException.class);

        assertThat(stored(draft)).isTrue();
    }

    @Test
    @DisplayName("a payment claim committed between the refresh and the delete makes the delete refuse")
    void claimBetweenRefreshAndDelete() throws Exception {
        final UUID draft = draft();
        final String paymentId = payment(draft, "created");
        answer(paymentId, "failed", true);
        CitizenPaymentRepository racing = new CitizenPaymentRepository(jdbc) {
            @Override
            public void recordStatus(UUID id, String status) {
                super.recordStatus(id, status);
                // The refresh has freed the draft; a start claims its next payment before the delete locks it.
                assertThat(claim(UUID.randomUUID(), uid, draft, revision(draft), "DP-" + UUID.randomUUID(), 4200))
                    .isTrue();
            }
        };
        CitizenDraftService service = serviceWith(racing, new GovUkPayClient(new GovUkPayProperties(
            PAY.baseUrl(), KEY, "", Duration.ofSeconds(1), Duration.ofSeconds(1))));

        assertThatThrownBy(() -> service.delete(new CitizenCaller(uid), draft))
            .isInstanceOf(CitizenDraftConflictError.class);

        assertThat(storedStatus(paymentId)).isEqualTo("failed");
        assertThat(stored(draft)).isTrue();
        assertThat(deletions(draft)).isZero();
    }

    @Test
    @DisplayName("a claim holding the draft when the delete locks it is seen once it commits: the delete refuses")
    void claimHoldingTheLock() throws Exception {
        final UUID draft = draft();
        final String owner = uid;
        final int revision = revision(draft);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch claimed = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            final TransactionTemplate inTransaction = new TransactionTemplate(transactions);
            final Future<?> claim = pool.submit(() -> inTransaction.executeWithoutResult(status -> {
                assertThat(paymentRows.claim(UUID.randomUUID(), owner, draft, revision, "DP-" + UUID.randomUUID(),
                    4200))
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
            final Future<DeleteOutcome> deleted = pool.submit(
                () -> inTransaction.execute(status -> drafts.deleteUnlessHoldsMoney(draft, owner)));

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!deleted.isDone() && !deleteIsWaitingOnALock()) {
                assertThat(System.nanoTime()).isLessThan(deadline);
                Thread.onSpinWait();
            }
            assertThat(deleted.isDone()).as("the delete must wait for the claim's share lock").isFalse();

            release.countDown();
            claim.get(30, TimeUnit.SECONDS);
            assertThat(deleted.get(30, TimeUnit.SECONDS)).isEqualTo(DeleteOutcome.HOLDS_MONEY);
            assertThat(stored(draft)).isTrue();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @ParameterizedTest(name = "a {0} draft holding a payment is 404, stays and asks GOV.UK Pay nothing")
    @ValueSource(strings = {"submitted", "expired"})
    void submittedOrExpiredIsNotFound(String which) throws Exception {
        UUID draft = draft();
        payment(draft, "submitted".equals(which) ? "success" : "started");
        if ("submitted".equals(which)) {
            jdbc.update("UPDATE deedpoll_citizen_application SET submitted_at = now() WHERE id = ?", draft);
        } else {
            jdbc.update("UPDATE deedpoll_citizen_application SET expires_at = now() - interval '1 day' WHERE id = ?",
                draft);
        }

        mvc.perform(as(delete(PATH + "/" + draft))).andExpect(status().isNotFound());

        assertThat(stored(draft)).isTrue();
        assertThat(deletions(draft)).isZero();
        assertThat(PAY.findAll(anyRequestedFor(anyUrl()))).isEmpty();
    }

    @ParameterizedTest(name = "the locked delete finds no {0} draft and deletes nothing")
    @ValueSource(strings = {"submitted", "expired"})
    void lockedDeleteFindsNoSubmittedOrExpiredDraft(String which) throws Exception {
        UUID draft = draft();
        jdbc.update("submitted".equals(which)
            ? "UPDATE deedpoll_citizen_application SET submitted_at = now() WHERE id = ?"
            : "UPDATE deedpoll_citizen_application SET expires_at = now() - interval '1 day' WHERE id = ?", draft);

        DeleteOutcome outcome = new TransactionTemplate(transactions)
            .execute(status -> drafts.deleteUnlessHoldsMoney(draft, uid));

        assertThat(outcome).isEqualTo(DeleteOutcome.NOT_FOUND);
        assertThat(stored(draft)).isTrue();
    }

    @Test
    @DisplayName("the locked delete needs a caller's transaction, so its lock and its re-check are one unit")
    void lockedDeleteNeedsATransaction() throws Exception {
        UUID draft = draft();

        assertThatThrownBy(() -> drafts.deleteUnlessHoldsMoney(draft, uid))
            .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    private boolean deleteIsWaitingOnALock() {
        Integer waiting = jdbc.queryForObject("""
            SELECT count(*) FROM pg_stat_activity
             WHERE wait_event_type = 'Lock' AND query LIKE '%FROM deedpoll_citizen_application%FOR UPDATE%'
            """, Integer.class);
        return waiting != null && waiting > 0;
    }

    private CitizenDraftService serviceWith(CitizenPaymentRepository payments, GovUkPayClient client) {
        return new CitizenDraftService(drafts, json, settings, audit, submissions, payments, client, transactions,
            timings);
    }
}
