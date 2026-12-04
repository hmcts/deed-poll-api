package uk.gov.hmcts.reform.deedpoll.ccd;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.http.Request;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import uk.gov.hmcts.reform.authorisation.filters.ServiceAuthFilter;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.auth.StubS2s;
import uk.gov.hmcts.reform.deedpoll.ccd.CcdLinkingService.Result;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;
import uk.gov.hmcts.reform.deedpoll.entity.CcdCreationAttempt;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.CcdCreationAttemptStatus;
import uk.gov.hmcts.reform.deedpoll.repository.CcdCreationAttemptRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Plan 02, Task 7: the linking operation against a fake CCD data-store, in every scenario the plan names -- success;
 * a lost response after CCD committed; a handler rollback; a conflicting existing link; a token refused between
 * start and submit; two workers racing on one record -- plus an expired claim and a case CCD shows under the wrong
 * case type. Each ends in one confirmed link or a visible {@code NeedsRepair}, and never a second case. Plan 02b,
 * Task 2 adds the submission flag and the wait: a failure before submission leaves it false, anything submitted
 * leaves it true, a claim lost before it is written submits nothing, and a released attempt waits for its
 * {@code notBefore}. Task 3 adds the sweep, switched on here: the case list request links at most
 * {@code max-records}, is not blocked by a stuck record, stops after one failure in an outage, and two at once make
 * one case per record.
 *
 * <p>The fake is WireMock on the outside, so the operation talks to it over HTTP through the real
 * {@code CoreCaseDataApi}, the real system-user password grant and the real S2S generator. On the inside it does
 * what data-store does for a decentralised case: it calls back into this service's own
 * {@code /ccd-persistence/cases}, as {@code ccd_data}, with the user's token and an {@code Idempotency-Key} derived
 * from the event token. So a case "created" here is a real binding and a real {@code ccd.case_data} row, committed
 * or rolled back by the SDK's own transaction, and "never a second case" is counted from the table.
 *
 * <p>Not {@code @Transactional}, for {@code CcdPersistenceSubmissionTest}'s reason. The decisions themselves are
 * pinned container-free in {@code CcdLinkingRuleTest} and {@code CcdLinkingServiceTest}; Docker-free CI runs those.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CcdLinkingScenariosTest extends AbstractPostgresContainerTest {

    private static final String SYSTEM_ROLE = "deed-poll-system-under-test";
    private static final String SYSTEM_USERNAME = "deed-poll-system-user";
    private static final String CCD_DATA = "ccd-data-s2s-token";
    private static final long REFERENCES_BASE = 1_700_000_000_000_000L;
    private static final AtomicLong DISPLAY_SERIALS = new AtomicLong(1);
    private static final CurrentUser ADMIN =
        CurrentUser.currentUser(List.of(Role.DEEDPOLL_ADMIN), "An Admin", "idam-admin");

    private static final Duration CREATE_MAX_WAIT = Duration.ofSeconds(2);
    private static final String CREATE_BODY =
        "{\"dateReceived\":\"2026-07-01T00:00:00.000Z\",\"type\":\"Adult\",\"newForename\":\"Ada\"}";

    private static final StubIdam IDAM = new StubIdam();
    private static final StubS2s S2S = new StubS2s();
    private static final FakeDataStore FAKE = new FakeDataStore();
    private static final WireMockServer DATA_STORE = new WireMockServer(options().dynamicPort().extensions(FAKE));

    /** The S2S token this service leases, which the fake sees on every call. */
    private static final String LEASED;

    static {
        IDAM.start();
        S2S.start();
        DATA_STORE.start();
        DATA_STORE.stubFor(any(anyUrl()).willReturn(aResponse()));
        LEASED = IDAM.accessToken();
    }

    @AfterAll
    static void stopStubs() {
        IDAM.stop();
        S2S.stop();
        DATA_STORE.stop();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.url", IDAM::baseUrl);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
        // Base32 the TOTP library accepts, and a secret for nothing: the stub leases to anyone.
        registry.add("idam.s2s-auth.totp-secret", () -> "AAAAAAAAAAAAAAAA");
        registry.add("idam.client.id", () -> "deed-poll-test-client");
        registry.add("idam.client.secret", () -> "not-a-real-secret");
        registry.add("idam.client.redirect_uri", () -> "http://localhost/oauth2/callback");
        registry.add("idam.system-user.username", () -> SYSTEM_USERNAME);
        // Each scenario stubs its own IDAM answer, a refusal included, so none may reuse an earlier one's token.
        registry.add("idam.system-user.token-max-age", () -> "PT0S");
        registry.add("idam.system-user.password", () -> "not-a-real-password");
        registry.add("core_case_data.api.url", DATA_STORE::baseUrl);
        registry.add("deedpoll.ccd.system-role", () -> SYSTEM_ROLE);
        // On here, and only in tests: the sweep scenarios drive linking through the case list request.
        registry.add("deedpoll.ccd.linking.sweep.enabled", () -> "true");
        // Short, so the stalled-CCD create proves the bound without a ten-second test.
        registry.add("deedpoll.ccd.linking.on-create.max-wait", CREATE_MAX_WAIT::toString);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CcdProperties ccd;

    @Autowired
    private CcdLinkingService linking;

    @Autowired
    private CcdCreationAttempts attempts;

    @Autowired
    private CcdAttemptRepairs repairs;

    @Autowired
    private CcdLinkingTimer timer;

    @Autowired
    private CcdLinkingProperties linkingProperties;

    @Autowired
    private CcdCreationAttemptRepository attemptRepository;

    @Autowired
    private DeedPollRepository deedPolls;

    @Autowired
    private JdbcTemplate jdbc;

    private void stubs() {
        IDAM.stubDefaults();
        // One userinfo serves the system user's callbacks and the staff caller whose case list request runs the
        // sweep, so it holds caseworker-deedpoll too: the /caseworker/** gate enforces by default.
        IDAM.stubUserInfoBody("""
            {
              "sub": "%s",
              "uid": "deed-poll-system-uid",
              "name": "Deed Poll System",
              "given_name": "Deed Poll",
              "family_name": "System",
              "roles": ["caseworker", "caseworker-deedpoll", "%s"]
            }
            """.formatted(StubIdam.SUBJECT, SYSTEM_ROLE));
        IDAM.stubPasswordGrant();
        S2S.reset();
        S2S.token(CCD_DATA, "ccd_data");
        S2S.lease(LEASED);
        FAKE.reset(mockMvc, ccd);
    }

    @BeforeEach
    void setUp() {
        clearTables();
        stubs();
    }

    @AfterEach
    void tearDown() {
        clearTables();
    }

    private void clearTables() {
        jdbc.execute("TRUNCATE ccd.case_data CASCADE");
        // A fenced record reads as gone to JPA, so its request goes first, or deleteAll would leave the record.
        jdbc.update("DELETE FROM deedpoll_deletion_request");
        attemptRepository.deleteAll();
        deedPolls.deleteAll();
    }

    @Test
    @DisplayName("success: one start, one submit, one case, and the attempt Linked -- as the system user, with S2S")
    void success() {
        String caseId = createCaseWithAttempt();

        assertThat(linking.link(caseId)).isEqualTo(Result.LINKED);

        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(boundReference(caseId)).isNotNull();
        assertThat(submissionMayHaveReached(caseId)).isTrue();
        assertThat(cases()).isOne();
        assertThat(FAKE.starts.get()).isOne();
        assertThat(FAKE.submits.get()).isOne();
        assertThat(FAKE.serviceAuthorisation.get()).isEqualTo("Bearer " + LEASED);
        assertThat(FAKE.authorisation.get()).startsWith("Bearer ");
        IDAM.server().verify(postRequestedFor(urlPathEqualTo("/o/token"))
            .withRequestBody(containing("username=" + SYSTEM_USERNAME)));

        // And again: nothing is sent for a record already linked.
        assertThat(linking.link(caseId)).isEqualTo(Result.ALREADY_LINKED);
        assertThat(FAKE.starts.get()).isOne();
    }

    @Test
    @DisplayName("a lost response after CCD committed is read, not retried: AwaitingConfirmation until CCD answers")
    void lostResponseAfterCommit() {
        String caseId = createCaseWithAttempt();
        FAKE.loseSubmitResponse = true;
        FAKE.unreadable.set(1);

        assertThat(linking.link(caseId)).isEqualTo(Result.CCD_UNANSWERED);
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.AwaitingConfirmation);
        assertThat(boundReference(caseId)).isNotNull();
        assertThat(submissionMayHaveReached(caseId)).isTrue();

        // CCD can be read again; reconciliation confirms what the binding said, and nothing was started twice.
        assertThat(linking.reconcileOutstanding()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(cases()).isOne();
        assertThat(FAKE.starts.get()).isOne();
        assertThat(FAKE.submits.get()).isOne();
        assertThat(FAKE.reads.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("a handler rollback leaves nothing bound; it waits out the settle window, then is a repair item")
    void handlerRollback() {
        String caseId = createCaseWithAttempt();
        jdbc.execute("""
            CREATE FUNCTION refuse_case_event_for_test() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
              RAISE EXCEPTION 'case_event refused by the test';
            END $$
            """);
        jdbc.execute("""
            CREATE TRIGGER refuse_case_event BEFORE INSERT ON ccd.case_event
              FOR EACH ROW EXECUTE FUNCTION refuse_case_event_for_test()
            """);
        try {
            assertThat(linking.link(caseId)).isEqualTo(Result.CCD_UNANSWERED);
        } finally {
            jdbc.execute("DROP TRIGGER refuse_case_event ON ccd.case_event");
            jdbc.execute("DROP FUNCTION refuse_case_event_for_test()");
        }
        assertThat(boundReference(caseId)).isNull();
        assertThat(cases()).isZero();

        // Inside the window a reconciliation only reads again.
        assertThat(linking.reconcileOutstanding()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.AwaitingConfirmation);

        ageAttempt(caseId);
        assertThat(linking.reconcileOutstanding()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.NeedsRepair);
        assertThat(detail(caseId)).isEqualTo(
            "No CCD case reference was bound to the record within the settle window");
        assertThat(linking.link(caseId)).isEqualTo(Result.NEEDS_REPAIR);
        assertThat(cases()).isZero();
        assertThat(FAKE.starts.get()).isOne();
        assertThat(FAKE.submits.get()).isOne();
    }

    @Test
    @DisplayName("a conflicting existing link is confirmed, not replaced: the record keeps its first case")
    void conflictingExistingLink() {
        String caseId = createCaseWithAttempt();
        long earlier = FAKE.references.incrementAndGet();
        // An earlier submission for the same record lands just before this one: CCD refuses the second with 422.
        FAKE.beforeSubmit = deedPollId -> FAKE.persist(earlier, deedPollId, "earlier-token", null);

        assertThat(linking.link(caseId)).isEqualTo(Result.LINKED);

        assertThat(boundReference(caseId)).isEqualTo(String.valueOf(earlier));
        assertThat(cases()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(FAKE.refusals.get()).isOne();
    }

    @Test
    @DisplayName("a token refused between start and submit created nothing, so the next due claim starts again, once")
    void tokenExpiryBetweenStartAndSubmit() {
        String caseId = createCaseWithAttempt();
        FAKE.expired.add("token-1");

        assertThat(linking.link(caseId)).isEqualTo(Result.RETRY_LATER);
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Pending);
        assertThat(detail(caseId)).isEqualTo("Submission refused: CCD answered HTTP 403");
        assertThat(boundReference(caseId)).isNull();
        assertThat(cases()).isZero();
        assertThat(submissionMayHaveReached(caseId)).isTrue();
        assertThat(jdbc.queryForObject("""
            SELECT "notBefore" > now() AT TIME ZONE 'UTC' + interval '4 minutes'
              FROM "deedpoll_ccdcreationattempt" WHERE "deedPollId" = ?
            """, Boolean.class, caseId)).isTrue();

        // Released with notBefore set: not claimed again, and nothing sent, until it is due.
        assertThat(linking.link(caseId)).isEqualTo(Result.RETRY_LATER);
        assertThat(FAKE.starts.get()).isOne();

        makeDue(caseId);
        assertThat(linking.link(caseId)).isEqualTo(Result.LINKED);
        assertThat(FAKE.starts.get()).isEqualTo(2);
        assertThat(cases()).isOne();
        assertThat(attempts.live(caseId)).isEmpty();
        assertThat(jdbc.queryForObject("""
            SELECT attempts FROM "deedpoll_ccdcreationattempt" WHERE "deedPollId" = ?
            """, Integer.class, caseId)).isEqualTo(2);
    }

    @Test
    @DisplayName("an IDAM failure before submission is released, and never marks the attempt as possibly submitted")
    void idamFailureLeavesTheFlagFalse() {
        String caseId = createCaseWithAttempt();
        IDAM.server().stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(urlPathEqualTo("/o/token"))
            .willReturn(aResponse().withStatus(500)));

        assertThat(linking.link(caseId)).isEqualTo(Result.RETRY_LATER);

        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Pending);
        assertThat(detail(caseId)).startsWith("Failed before submission: ");
        assertThat(submissionMayHaveReached(caseId)).isFalse();
        assertThat(FAKE.starts.get()).isZero();
        assertThat(FAKE.submits.get()).isZero();
    }

    @Test
    @DisplayName("a refused start is released, and never marks the attempt as possibly submitted")
    void startCaseFailureLeavesTheFlagFalse() {
        String caseId = createCaseWithAttempt();
        FAKE.startStatus = 503;

        assertThat(linking.link(caseId)).isEqualTo(Result.RETRY_LATER);

        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Pending);
        assertThat(detail(caseId)).isEqualTo("Failed before submission: CCD answered HTTP 503");
        assertThat(submissionMayHaveReached(caseId)).isFalse();
        assertThat(FAKE.starts.get()).isOne();
        assertThat(FAKE.submits.get()).isZero();
    }

    @Test
    @DisplayName("a claim lost between the start and the flag write submits nothing, and leaves the flag false")
    void claimLostBeforeTheFlagSubmitsNothing() {
        String caseId = createCaseWithAttempt();
        // What reconciliation does to a claim it reads as expired, done while the worker waits on startCase.
        FAKE.duringStart = () -> jdbc.update("""
            UPDATE "deedpoll_ccdcreationattempt"
               SET status = 'AwaitingConfirmation', "claimedBy" = NULL, "leaseExpiresAt" = NULL
             WHERE "deedPollId" = ?
            """, caseId);

        assertThat(linking.link(caseId)).isEqualTo(Result.AWAITING_CONFIRMATION);

        assertThat(FAKE.starts.get()).isOne();
        assertThat(FAKE.submits.get()).isZero();
        assertThat(submissionMayHaveReached(caseId)).isFalse();
        assertThat(boundReference(caseId)).isNull();
        assertThat(cases()).isZero();
    }

    @Test
    @DisplayName("two workers racing on one record: one start, one case, one of them LINKED")
    void twoWorkersRace() throws Exception {
        String caseId = createCaseWithAttempt();
        FAKE.startDelay = Duration.ofMillis(500);
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            List<Future<Result>> results = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                results.add(workers.submit(() -> {
                    go.await();
                    return linking.link(caseId);
                }));
            }
            go.countDown();
            List<Result> seen = new ArrayList<>();
            for (Future<Result> result : results) {
                seen.add(result.get(30, TimeUnit.SECONDS));
            }
            assertThat(seen).containsOnlyOnce(Result.LINKED);
            assertThat(seen).allMatch(result -> result == Result.LINKED || result == Result.IN_PROGRESS
                || result == Result.ALREADY_LINKED);
        } finally {
            workers.shutdownNow();
        }
        assertThat(FAKE.starts.get()).isOne();
        assertThat(cases()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
    }

    @Test
    @DisplayName("an expired claim goes to reconciliation, which confirms a submission that did land and starts none")
    void expiredClaimIsReconciled() {
        String caseId = createCaseWithAttempt();
        CcdCreationAttempt attempt = attempts.live(caseId).orElseThrow();
        assertThat(attempts.claim(attempt.getId(), "a-worker-that-died", Duration.ofMinutes(5))).isPresent();
        jdbc.update("""
            UPDATE "deedpoll_ccdcreationattempt" SET "leaseExpiresAt" = "leaseExpiresAt" - interval '1 day'
             WHERE id = ?
            """, attempt.getId());

        assertThat(linking.reconcileOutstanding()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.AwaitingConfirmation);

        // The dead worker's submission reaches this service after all.
        FAKE.persist(FAKE.references.incrementAndGet(), caseId, "the-dead-workers-token", null);
        assertThat(linking.reconcileOutstanding()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(FAKE.starts.get()).isZero();
        assertThat(cases()).isOne();
    }

    @Test
    @DisplayName("a case CCD shows under another case type contradicts the binding: repair at once, no second case")
    void contradictedCaseTypeNeedsRepair() {
        String caseId = createCaseWithAttempt();
        FAKE.loseSubmitResponse = true;
        FAKE.caseTypeShown = "SOME_OTHER_CASE_TYPE";

        assertThat(linking.link(caseId)).isEqualTo(Result.NEEDS_REPAIR);

        assertThat(detail(caseId)).isEqualTo("CCD's case does not match the record's binding");
        assertThat(boundReference(caseId)).isNotNull();
        assertThat(cases()).isOne();
        assertThat(FAKE.starts.get()).isOne();
    }

    @Test
    @DisplayName("sweep: one list request links at most max-records records, oldest first")
    void sweepLinksAtMostMaxRecords() throws Exception {
        String oldest = unlinkedRecord(3);
        String middle = unlinkedRecord(2);
        final String newest = unlinkedRecord(1);

        listCases();

        assertThat(status(oldest)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(status(middle)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(newest)).isEmpty();
        assertThat(boundReference(newest)).isNull();
        assertThat(cases()).isEqualTo(2);

        listCases();
        assertThat(status(newest)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(cases()).isEqualTo(3);
    }

    @Test
    @DisplayName("sweep: a NeedsRepair record at the head of the queue does not block the one behind it")
    void sweepIsNotBlockedByAStuckHead() throws Exception {
        String stuck = unlinkedRecord(2);
        assertThat(attempts.open(stuck)).isPresent();
        jdbc.update("""
            UPDATE "deedpoll_ccdcreationattempt" SET "status" = 'NeedsRepair' WHERE "deedPollId" = ?
            """, stuck);
        String next = unlinkedRecord(1);

        listCases();

        assertThat(status(next)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(status(stuck)).isEqualTo(CcdCreationAttemptStatus.NeedsRepair);
        assertThat(cases()).isOne();
    }

    @Test
    @DisplayName("sweep: a CCD outage stops it after one failed call, and the list still answers 200 with its body")
    void sweepStopsOnAnOutage() throws Exception {
        String first = unlinkedRecord(2);
        final String second = unlinkedRecord(1);
        FAKE.startStatus = 503;

        String answered = listCases();

        assertThat(FAKE.starts.get()).isOne();
        assertThat(status(first)).isEqualTo(CcdCreationAttemptStatus.Pending);
        assertThat(detail(first)).isEqualTo("Failed before submission: CCD answered HTTP 503");
        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(second)).isEmpty();
        assertThat(cases()).isZero();

        // The first is waiting out retry-after, so the second is the head now -- and CCD is still down.
        assertThat(listCases()).isEqualTo(answered);
        assertThat(FAKE.starts.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("sweep: a bound case CCD cannot read stops reconciliation after one read, and settles nothing")
    void sweepReconciliationStopsOnAnUnreadableCase() throws Exception {
        String first = createCaseWithAttempt();
        final String second = createCaseWithAttempt();
        FAKE.loseSubmitResponse = true;
        FAKE.unreadable.set(Integer.MAX_VALUE);
        assertThat(linking.link(first)).isEqualTo(Result.CCD_UNANSWERED);
        assertThat(linking.link(second)).isEqualTo(Result.CCD_UNANSWERED);
        FAKE.reads.set(0);

        listCases();

        assertThat(FAKE.reads.get()).isOne();
        assertThat(status(first)).isEqualTo(CcdCreationAttemptStatus.AwaitingConfirmation);
        assertThat(status(second)).isEqualTo(CcdCreationAttemptStatus.AwaitingConfirmation);
    }

    @Test
    @DisplayName("an admin's reconciliation of a bound record is linked by the next list request, starting nothing")
    void reconcileAgainIsLinkedByTheNextListRequest() throws Exception {
        String caseId = createCaseWithAttempt();
        FAKE.loseSubmitResponse = true;
        FAKE.unreadable.set(Integer.MAX_VALUE);
        assertThat(linking.link(caseId)).isEqualTo(Result.CCD_UNANSWERED);
        ageAttempt(caseId);
        assertThat(linking.reconcileOutstanding()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.NeedsRepair);

        FAKE.unreadable.set(0);
        repairs.reconcileAgain(attempts.live(caseId).orElseThrow().getId().toString(), ADMIN);
        listCases();

        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(FAKE.starts.get()).isOne();
        assertThat(cases()).isOne();
    }

    @Test
    @DisplayName("an admin's reconciliation restarts the settle window: an unbound record waits, not straight back")
    void reconcileAgainRestartsTheSettleWindow() {
        String caseId = createCaseWithAttempt();
        jdbc.update("""
            UPDATE "deedpoll_ccdcreationattempt" SET "status" = 'NeedsRepair' WHERE "deedPollId" = ?
            """, caseId);
        ageAttempt(caseId);

        repairs.reconcileAgain(attempts.live(caseId).orElseThrow().getId().toString(), ADMIN);
        assertThat(linking.reconcileOutstanding()).isOne();

        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.AwaitingConfirmation);
        assertThat(FAKE.starts.get()).isZero();
    }

    @Test
    @DisplayName("an attempt out of tries on refusals can be reconciled, then retried from scratch, and links once")
    void exhaustedOnRefusalsIsRetriedFromScratch() {
        String caseId = createCaseWithAttempt();
        UUID attempt = exhaustOnRefusals(caseId);

        // Reconciling first keeps the proof: it finds nothing bound, and gives the attempt back still retryable.
        repairs.reconcileAgain(attempt.toString(), ADMIN);
        assertThat(provenNothingCreated(caseId)).isTrue();
        ageAttempt(caseId);
        assertThat(linking.reconcileOutstanding()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.NeedsRepair);
        assertThat(summary(attempt).canRetryFromScratch()).isTrue();

        CcdAttemptSummary retried = repairs.retryFromScratch(attempt.toString(), ADMIN);
        assertThat(retried.status()).isEqualTo(CcdCreationAttemptStatus.Pending);
        assertThat(retried.tries()).isZero();
        assertThat(retried.canRetryFromScratch()).isFalse();
        assertThat(submissionMayHaveReached(caseId)).as("the attempt's history").isTrue();
        assertThat(provenNothingCreated(caseId)).as("the fresh run must earn its own").isFalse();

        assertThat(linking.link(caseId)).isEqualTo(Result.LINKED);
        assertThat(cases()).isOne();
        assertThat(boundReference(caseId)).isNotNull();
        // Every refused try, then the one that linked.
        assertThat(FAKE.starts.get()).isEqualTo(linkingProperties.maxAttempts() + 1);
        assertThat(FAKE.submits.get()).isEqualTo(linkingProperties.maxAttempts() + 1);
    }

    @Test
    @DisplayName("after a retry from scratch, an unknown outcome that ends in NeedsRepair is not retried again: a 409")
    void unknownOutcomeAfterARetryIsNotRetriedAgain() {
        String caseId = createCaseWithAttempt();
        UUID attempt = exhaustOnRefusals(caseId);
        repairs.retryFromScratch(attempt.toString(), ADMIN);

        // The fresh run's submission gets no answer and binds nothing: nobody can say whether CCD kept a case.
        jdbc.execute("""
            CREATE FUNCTION refuse_case_event_for_test() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
              RAISE EXCEPTION 'case_event refused by the test';
            END $$
            """);
        jdbc.execute("""
            CREATE TRIGGER refuse_case_event BEFORE INSERT ON ccd.case_event
              FOR EACH ROW EXECUTE FUNCTION refuse_case_event_for_test()
            """);
        try {
            assertThat(linking.link(caseId)).isEqualTo(Result.CCD_UNANSWERED);
        } finally {
            jdbc.execute("DROP TRIGGER refuse_case_event ON ccd.case_event");
            jdbc.execute("DROP FUNCTION refuse_case_event_for_test()");
        }
        ageAttempt(caseId);
        assertThat(linking.reconcileOutstanding()).isOne();
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.NeedsRepair);
        assertThat(provenNothingCreated(caseId)).isFalse();
        assertThat(summary(attempt).canRetryFromScratch()).isFalse();

        String attemptId = attempt.toString();
        assertThatThrownBy(() -> repairs.retryFromScratch(attemptId, ADMIN))
            .isInstanceOf(ConflictError.class)
            .hasMessage(CcdAttemptRepairs.MAY_HAVE_REACHED);
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.NeedsRepair);
        assertThat(FAKE.starts.get()).isEqualTo(linkingProperties.maxAttempts() + 1);
        assertThat(cases()).isZero();
    }

    /**
     * Spends every try of the record's attempt on a refused submission with nothing bound -- an expired event token,
     * which CCD answers 403 -- and checks it lands in NeedsRepair submitted but proven to have created nothing.
     */
    private UUID exhaustOnRefusals(String caseId) {
        int tries = linkingProperties.maxAttempts();
        for (int n = 1; n <= tries; n++) {
            FAKE.expired.add("token-" + n);
        }
        for (int n = 1; n < tries; n++) {
            assertThat(linking.link(caseId)).isEqualTo(Result.RETRY_LATER);
            makeDue(caseId);
        }
        assertThat(linking.link(caseId)).isEqualTo(Result.NEEDS_REPAIR);

        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.NeedsRepair);
        assertThat(detail(caseId)).isEqualTo("Submission refused: CCD answered HTTP 403; no attempts left");
        assertThat(submissionMayHaveReached(caseId)).isTrue();
        assertThat(provenNothingCreated(caseId)).isTrue();
        assertThat(boundReference(caseId)).isNull();
        assertThat(cases()).isZero();
        assertThat(FAKE.submits.get()).isEqualTo(tries);
        UUID attempt = attempts.live(caseId).orElseThrow().getId();
        assertThat(summary(attempt).canRetryFromScratch()).isTrue();
        return attempt;
    }

    private CcdAttemptSummary summary(UUID attempt) {
        return attempts.row(attempt).map(CcdAttemptSummary::of).orElseThrow();
    }

    @Test
    @DisplayName("sweep: two list requests at once make one case per record")
    void concurrentSweepsMakeOneCasePerRecord() throws Exception {
        String first = unlinkedRecord(2);
        final String second = unlinkedRecord(1);
        // Long enough that both requests select both records before either has claimed anything.
        FAKE.startDelay = Duration.ofMillis(300);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<String>> lists = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                lists.add(pool.submit(() -> {
                    go.await();
                    return listCases();
                }));
            }
            go.countDown();
            for (Future<String> list : lists) {
                list.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(status(first)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(status(second)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(first)).hasSize(1);
        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(second)).hasSize(1);
        assertThat(cases()).isEqualTo(2);
        assertThat(FAKE.submits.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("timer: one run links a due record with no list request at all")
    void timerLinksWithoutAListRequest() {
        String caseId = unlinkedRecord(1);

        timer.run();

        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(boundReference(caseId)).isNotNull();
        assertThat(cases()).isOne();
    }

    @Test
    @DisplayName("timer: a CCD outage spends one try per run on the head record only, which then waits notBefore")
    void timerSpendsOneTryPerRunInAnOutage() {
        final String first = unlinkedRecord(3);
        final String second = unlinkedRecord(2);
        final String third = unlinkedRecord(1);
        FAKE.startStatus = 503;

        timer.run();

        assertThat(FAKE.starts.get()).isOne();
        assertThat(tries(first)).isOne();
        assertThat(status(first)).isEqualTo(CcdCreationAttemptStatus.Pending);
        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(second)).isEmpty();
        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(third)).isEmpty();

        // The first waits out its notBefore, so the next run's head is the second -- one try again, on it alone.
        timer.run();

        assertThat(FAKE.starts.get()).isEqualTo(2);
        assertThat(tries(first)).isOne();
        assertThat(tries(second)).isOne();
        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(third)).isEmpty();

        // Both waits over: the oldest is the head again, and still only it spends a try.
        makeDue(first);
        makeDue(second);
        timer.run();

        assertThat(FAKE.starts.get()).isEqualTo(3);
        assertThat(tries(first)).isEqualTo(2);
        assertThat(tries(second)).isOne();
        assertThat(status(first)).isEqualTo(CcdCreationAttemptStatus.Pending);
        assertThat(cases()).isZero();

        // CCD recovers: the next due run links what it reaches, and nothing is created twice.
        FAKE.startStatus = 0;
        makeDue(first);
        makeDue(second);
        timer.run();

        assertThat(status(first)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(status(second)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(cases()).isEqualTo(2);
    }

    @Test
    @DisplayName("timer: two pods' runs at once make one case per record")
    void concurrentTimerRunsMakeOneCasePerRecord() throws Exception {
        String first = unlinkedRecord(2);
        final String second = unlinkedRecord(1);
        // Long enough that both runs select both records before either has claimed anything.
        FAKE.startDelay = Duration.ofMillis(300);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<?>> runs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                runs.add(pool.submit(() -> {
                    go.await();
                    timer.run();
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> run : runs) {
                run.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(status(first)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(status(second)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(first)).hasSize(1);
        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(second)).hasSize(1);
        assertThat(cases()).isEqualTo(2);
        assertThat(FAKE.submits.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("timer: a record a deletion request names is never claimed, and the one behind it still links")
    void timerNeverClaimsAFencedRecord() {
        String fenced = unlinkedRecord(2);
        final String next = unlinkedRecord(1);
        fence(fenced);

        timer.run();

        assertThat(attemptRepository.findByDeedPollIdOrderByCreatedOnAsc(fenced)).isEmpty();
        assertThat(boundReference(fenced)).isNull();
        assertThat(status(next)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(FAKE.starts.get()).isOne();
        assertThat(cases()).isOne();
    }

    @Test
    @DisplayName("create: the new case is linked to its CCD case before the create answers, with no list request")
    void createLinksWithinTheRequest() throws Exception {
        String caseId = createCase().path("id").asText();

        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(boundReference(caseId)).isNotNull();
        assertThat(cases()).isOne();
        assertThat(FAKE.starts.get()).isOne();
    }

    @Test
    @DisplayName("create: with CCD down it is still 201 with the same body, and the record is due for the timer")
    void createWithCcdDown() throws Exception {
        final JsonNode healthy = createCase();
        FAKE.startStatus = 503;

        final JsonNode down = createCase();
        String caseId = down.path("id").asText();

        assertThat(withoutIdentity(down)).isEqualTo(withoutIdentity(healthy));
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Pending);
        assertThat(tries(caseId)).isOne();
        assertThat(boundReference(caseId)).isNull();

        FAKE.startStatus = 0;
        makeDue(caseId);
        timer.run();

        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(cases()).isEqualTo(2);
    }

    @Test
    @DisplayName("create: a create refused by validation calls nothing in ccd/ and opens no attempt")
    void refusedCreateLinksNothing() throws Exception {
        DATA_STORE.resetRequests();
        MvcResult result = mockMvc.perform(post("/caseworker/cases")
                .header("Authorization", "Bearer " + IDAM.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"newForename\":\"Ada\"}"))
            .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(attemptRepository.count()).isZero();
        assertThat(FAKE.starts.get()).isZero();
        assertThat(DATA_STORE.getAllServeEvents()).isEmpty();
    }

    @Test
    @DisplayName("create: a stalled CCD holds the create for max-wait at most; the link finishes after the answer")
    void createIsBoundedWhenCcdStalls() throws Exception {
        final Duration stall = CREATE_MAX_WAIT.multipliedBy(2);
        FAKE.startDelay = stall;
        String caseId = null;
        final long started = System.nanoTime();
        Throwable failure = null;
        try {
            caseId = createCase().path("id").asText();
            Duration took = Duration.ofNanos(System.nanoTime() - started);

            assertThat(took).isLessThan(stall);
            assertThat(boundReference(caseId)).isNull();
        } catch (Throwable thrown) {
            failure = thrown;
            throw thrown;
        } finally {
            // Carried on in the background: wait for it whatever the assertions above said, so a failure here
            // cannot leave a link running into the next test's clean-up. A wait that times out must not replace
            // the failure that was already in flight, so it is attached to it instead.
            try {
                awaitBackgroundLink(caseId);
            } catch (RuntimeException | Error waited) {
                if (failure == null) {
                    throw waited;
                }
                failure.addSuppressed(waited);
            } finally {
                FAKE.startDelay = Duration.ZERO;
            }
        }
        // The link can only finish once the stalled start answers. If the fake stopped stalling, the bounded-create
        // assertion above would pass for the wrong reason, so prove the stall happened.
        assertThat(Duration.ofNanos(System.nanoTime() - started))
            .as("the link finished only after CCD's stalled answer")
            .isGreaterThanOrEqualTo(stall);
        // Linked once CCD answers, and once only.
        assertThat(status(caseId)).isEqualTo(CcdCreationAttemptStatus.Linked);
        assertThat(cases()).isOne();
        assertThat(FAKE.starts.get()).isOne();
    }

    /** Waits for the record's background CCD link to finish; nothing to wait for when the create never returned. */
    private void awaitBackgroundLink(String caseId) {
        if (caseId == null) {
            return;
        }
        await("the background CCD link to finish")
            .pollInterval(Duration.ofMillis(100))
            .atMost(Duration.ofSeconds(20))
            .until(() -> status(caseId) == CcdCreationAttemptStatus.Linked);
    }

    /** POST /caseworker/cases as a caseworker, which must answer 201; its body. */
    private JsonNode createCase() throws Exception {
        MvcResult result = mockMvc.perform(post("/caseworker/cases")
                .header("Authorization", "Bearer " + IDAM.accessToken())
                .contentType(MediaType.APPLICATION_JSON)
                .content(CREATE_BODY))
            .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        return new ObjectMapper().readTree(result.getResponse().getContentAsString());
    }

    /** A create's body without what differs between any two creates: its id, reference and timestamps. */
    private static JsonNode withoutIdentity(JsonNode created) {
        ObjectNode copy = created.deepCopy();
        copy.remove(List.of("id", "referencenumber", "displayReference", "createdOn", "modifiedOn"));
        return copy;
    }

    /** The claims the record's latest attempt has had. */
    private int tries(String caseId) {
        return jdbc.queryForObject("""
            SELECT "attempts" FROM "deedpoll_ccdcreationattempt" WHERE "deedPollId" = ?
             ORDER BY "createdOn" DESC LIMIT 1
            """, Integer.class, caseId);
    }

    /** A Delivery Manager's deletion request naming the record, which fences it. */
    private void fence(String caseId) {
        jdbc.update("""
            INSERT INTO deedpoll_deletion_request (id, case_id, idempotency_key, reason, note, fingerprint,
                expected_last_changed_on, requested_by_subject, requested_by_name, requested_at, restorable_until,
                status)
            VALUES (?, ?, ?, 'DUPLICATE', 'Duplicate of an application made the same day', ?, now(), 'dm-subject',
                'Dee Manager', now(), now() + interval '14 days', 'Pending')
            """, UUID.randomUUID(), caseId, UUID.randomUUID(), "0".repeat(64));
    }

    /**
     * GET /caseworker/cases as a caseworker, which must answer 200; its body.
     */
    private String listCases() throws Exception {
        MvcResult result = mockMvc.perform(get("/caseworker/cases")
                .header("Authorization", "Bearer " + IDAM.accessToken()))
            .andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        return result.getResponse().getContentAsString();
    }

    /**
     * A record with no attempt and no binding, created {@code days} ago, which the sweep has to find itself.
     */
    private String unlinkedRecord(int days) {
        String id = deedPolls.save(new DeedPoll()).getId();
        jdbc.update("UPDATE deedpoll_deedpoll SET \"displayReference\" = ?, \"createdOn\" = now() - make_interval("
            + "days => ?) WHERE id = ?", "KBDP2026-%06d".formatted(DISPLAY_SERIALS.getAndIncrement()), days, id);
        return id;
    }

    private String createCaseWithAttempt() {
        String id = deedPolls.save(new DeedPoll()).getId();
        jdbc.update("UPDATE deedpoll_deedpoll SET \"displayReference\" = ? WHERE id = ?",
            "KBDP2026-%06d".formatted(DISPLAY_SERIALS.getAndIncrement()), id);
        assertThat(attempts.open(id)).isPresent();
        return id;
    }

    /** The status of the record's latest attempt, live or not. */
    private CcdCreationAttemptStatus status(String caseId) {
        return CcdCreationAttemptStatus.valueOf(jdbc.queryForObject("""
            SELECT status::text FROM "deedpoll_ccdcreationattempt" WHERE "deedPollId" = ?
             ORDER BY "createdOn" DESC LIMIT 1
            """, String.class, caseId));
    }

    private String detail(String caseId) {
        return jdbc.queryForObject("""
            SELECT "failureDetail" FROM "deedpoll_ccdcreationattempt" WHERE "deedPollId" = ?
             ORDER BY "createdOn" DESC LIMIT 1
            """, String.class, caseId);
    }

    private boolean submissionMayHaveReached(String caseId) {
        return jdbc.queryForObject("""
            SELECT "submissionMayHaveReached" FROM "deedpoll_ccdcreationattempt" WHERE "deedPollId" = ?
             ORDER BY "createdOn" DESC LIMIT 1
            """, Boolean.class, caseId);
    }

    private boolean provenNothingCreated(String caseId) {
        return jdbc.queryForObject("""
            SELECT "provenNothingCreated" FROM "deedpoll_ccdcreationattempt" WHERE "deedPollId" = ?
             ORDER BY "createdOn" DESC LIMIT 1
            """, Boolean.class, caseId);
    }

    /** Puts a released attempt's notBefore behind it, as waiting out retry-after would. */
    private void makeDue(String caseId) {
        jdbc.update("""
            UPDATE "deedpoll_ccdcreationattempt" SET "notBefore" = "notBefore" - interval '1 day'
             WHERE "deedPollId" = ?
            """, caseId);
    }

    /** Puts the record's attempt a day past its last move, and so past the settle window. */
    private void ageAttempt(String caseId) {
        jdbc.update("""
            UPDATE "deedpoll_ccdcreationattempt" SET "modifiedOn" = "modifiedOn" - interval '1 day'
             WHERE "deedPollId" = ?
            """, caseId);
    }

    private String boundReference(String caseId) {
        return jdbc.queryForObject("SELECT \"ccdCaseReference\" FROM deedpoll_deedpoll WHERE id = ?", String.class,
            caseId);
    }

    private Integer cases() {
        return jdbc.queryForObject("SELECT count(*) FROM ccd.case_data", Integer.class);
    }

    /**
     * Data-store, as far as a decentralised case type sees it: the three case API calls the operation makes, each
     * answered by calling back into this service's persistence API the way data-store does.
     *
     * <p>The event token is {@code token-N}; the {@code Idempotency-Key} data-store sends is derived from it, as
     * data-store's {@code IdempotencyKeyHolder} derives its own, so a fresh start is a fresh key.
     */
    static final class FakeDataStore implements ResponseDefinitionTransformerV2 {

        private static final Pattern START = Pattern.compile("/case-types/([^/]+)/event-triggers/([^/?]+)");
        private static final Pattern SUBMIT = Pattern.compile("/case-types/([^/]+)/cases");
        private static final Pattern READ = Pattern.compile("/cases/(\\d+)");

        private final ObjectMapper json = new ObjectMapper();

        final AtomicLong references = new AtomicLong(REFERENCES_BASE);
        final AtomicInteger starts = new AtomicInteger();
        final AtomicInteger submits = new AtomicInteger();
        final AtomicInteger refusals = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();
        /** How many reads to answer 503 before answering. */
        final AtomicInteger unreadable = new AtomicInteger();
        final Set<String> expired = ConcurrentHashMap.newKeySet();
        final AtomicReference<String> authorisation = new AtomicReference<>();
        final AtomicReference<String> serviceAuthorisation = new AtomicReference<>();

        volatile boolean loseSubmitResponse;
        volatile Duration startDelay = Duration.ZERO;
        /** A status to answer every start with instead of a token, or 0 to answer normally. */
        volatile int startStatus;
        /** Runs as each start is answered: whatever happens to the attempt while its worker waits on CCD. */
        volatile Runnable duringStart = () -> {
        };
        volatile String caseTypeShown;
        volatile Consumer<String> beforeSubmit = deedPollId -> {
        };

        private volatile MockMvc mockMvc;
        private volatile CcdProperties ccd;

        void reset(MockMvc mockMvc, CcdProperties ccd) {
            this.mockMvc = mockMvc;
            this.ccd = ccd;
            starts.set(0);
            submits.set(0);
            refusals.set(0);
            reads.set(0);
            unreadable.set(0);
            expired.clear();
            authorisation.set(null);
            serviceAuthorisation.set(null);
            loseSubmitResponse = false;
            startDelay = Duration.ZERO;
            startStatus = 0;
            duringStart = () -> {
            };
            caseTypeShown = null;
            beforeSubmit = deedPollId -> {
            };
        }

        @Override
        public String getName() {
            return "fake-ccd-data-store";
        }

        @Override
        public ResponseDefinition transform(ServeEvent serveEvent) {
            Request request = serveEvent.getRequest();
            String path = request.getUrl().split("\\?")[0];
            try {
                Matcher start = START.matcher(path);
                if ("GET".equals(request.getMethod().getName()) && start.matches()) {
                    return start(request);
                }
                if ("POST".equals(request.getMethod().getName()) && SUBMIT.matcher(path).matches()) {
                    return submit(request);
                }
                Matcher read = READ.matcher(path);
                if ("GET".equals(request.getMethod().getName()) && read.matches()) {
                    return read(request, read.group(1));
                }
                return answer(404, "{}");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private ResponseDefinition start(Request request) {
            authorisation.set(request.getHeader("Authorization"));
            serviceAuthorisation.set(request.getHeader(ServiceAuthFilter.AUTHORISATION));
            final int n = starts.incrementAndGet();
            duringStart.run();
            int status = startStatus;
            ResponseDefinition response = status == 0 ? answer(200, """
                {"token": "token-%d", "event_id": "%s", "case_details": null}
                """.formatted(n, DeedPollCaseType.LINK_DEED_POLL)) : answer(status, "{}");
            return ResponseDefinitionBuilder.like(response)
                .withFixedDelay(Math.toIntExact(startDelay.toMillis()))
                .build();
        }

        private ResponseDefinition submit(Request request) throws Exception {
            submits.incrementAndGet();
            JsonNode content = json.readTree(request.getBodyAsString());
            String token = content.path("event_token").asText();
            if (expired.contains(token)) {
                return answer(403, "{\"message\": \"Cannot validate provided event token\"}");
            }
            String deedPollId = content.path("data").path("deedPollId").asText();
            beforeSubmit.accept(deedPollId);

            long reference = references.incrementAndGet();
            MvcResult result;
            try {
                result = persist(reference, deedPollId, token, request.getHeader("Authorization"));
            } catch (RuntimeException failed) {
                // The persistence API threw: data-store answers 5xx, and keeps its own pointer.
                return answer(500, "{\"message\": \"callback failed\"}");
            }
            JsonNode persisted = json.readTree(result.getResponse().getContentAsString());
            if (result.getResponse().getStatus() != 200) {
                return answer(500, "{}");
            }
            if (persisted.path("errors").size() > 0) {
                refusals.incrementAndGet();
                return answer(422, "{\"message\": \"Case data validation failed\"}");
            }
            if (loseSubmitResponse) {
                return aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER).build();
            }
            return answer(201, caseDetails(reference, persisted.path("case_details")));
        }

        private ResponseDefinition read(Request request, String reference) throws Exception {
            reads.incrementAndGet();
            if (unreadable.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                return answer(503, "{}");
            }
            MvcResult result = mockMvc.perform(get("/ccd-persistence/cases").param("case-refs", reference)
                    .header(ServiceAuthFilter.AUTHORISATION, "Bearer " + CCD_DATA)
                    .header("Authorization", request.getHeader("Authorization")))
                .andReturn();
            JsonNode found = json.readTree(result.getResponse().getContentAsString());
            if (!found.isArray() || found.isEmpty()) {
                return answer(404, "{}");
            }
            return answer(200, caseDetails(Long.parseLong(reference), found.get(0).path("case_details")));
        }

        /**
         * Sends a creation event for {@code deedPollId} to the persistence API, as data-store does.
         *
         * @param authorisation the user's bearer token to forward, or null for a fresh one
         */
        MvcResult persist(long reference, String deedPollId, String token, String authorisation) {
            String body = """
                {
                  "case_details": {
                    "id": %d,
                    "jurisdiction": "%s",
                    "case_type_id": "%s",
                    "state": "Registered",
                    "security_classification": "PUBLIC",
                    "case_data": {"deedPollId": "%s"}
                  },
                  "event_details": {"case_type": "%s", "event_id": "%s", "event_name": "Link deed poll"},
                  "internal_case_id": %d
                }
                """.formatted(reference, ccd.jurisdictionId(), ccd.caseTypeId(), deedPollId, ccd.caseTypeId(),
                DeedPollCaseType.LINK_DEED_POLL, reference - REFERENCES_BASE);
            try {
                return mockMvc.perform(post("/ccd-persistence/cases")
                        .header(ServiceAuthFilter.AUTHORISATION, "Bearer " + CCD_DATA)
                        .header("Authorization", authorisation != null ? authorisation : "Bearer " + IDAM.accessToken())
                        .header("Idempotency-Key",
                            UUID.nameUUIDFromBytes(token.getBytes(StandardCharsets.UTF_8)).toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                    .andReturn();
            } catch (Exception e) {
                throw new IllegalStateException("the persistence API failed", e);
            }
        }

        /** A case as CCD's case API shows one, composed from what the persistence API answered. */
        private String caseDetails(long reference, JsonNode persisted) throws Exception {
            ObjectNode shown = json.createObjectNode();
            shown.put("id", reference);
            shown.put("jurisdiction", ccd.jurisdictionId());
            shown.put("case_type_id", caseTypeShown != null ? caseTypeShown : persisted.path("case_type_id").asText());
            shown.put("state", persisted.path("state").asText());
            shown.set("case_data", persisted.path("case_data"));
            return json.writeValueAsString(shown);
        }

        private static ResponseDefinition answer(int status, String body) {
            return aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)
                .build();
        }
    }
}
