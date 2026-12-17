package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.auth.StubS2s;
import uk.gov.hmcts.reform.deedpoll.ccd.CaseDocumentsEvent;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenEvidenceAttachment.Outcome;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollPatch;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollService;
import uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField;
import uk.gov.hmcts.reform.deedpoll.domain.staging.OwnedStaging;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPollSupportingDocumentType;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenEvidenceRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollSupportingDocumentTypeRepository;
import uk.gov.hmcts.reform.deedpoll.storage.StagedPayloads;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Plan 20261214-citizen-5a, Task 4: the attachment job against WireMock for CDAM and CCD data-store and a real
 * database for the queue, the stages and the document rows. Each test calls {@link CitizenEvidenceAttachment#run}
 * itself; the timer's first run is pushed beyond the test. Task 5's staff retry is driven over HTTP here too, because
 * its safe and unsafe cases are the job's own outcomes, and one context serves both.
 */
@SpringBootTest(properties = {
    "deedpoll.documents.store=cdam",
    "deedpoll.documents.staging.enabled=true",
    "deedpoll.documents.staging.max-total-bytes=26214400",
    "deedpoll.documents.staging.record-max-files=2",
    "deedpoll.documents.staging.record-max-bytes=26214400",
    "deedpoll.documents.staging.record-expiry=1h",
    "deedpoll.documents.staging.cleanup-interval-ms=3600000",
    "deedpoll.documents.staging.cleanup-rows=2",
    "deedpoll.documents.staging.cleanup-bytes=26214400",
    "deedpoll.documents.staging.cleanup-time=2s",
    "deedpoll.citizen.evidence.attach-initial-delay=PT10H",
    "deedpoll.citizen.evidence.attach-interval=PT10H",
    "deedpoll.citizen.evidence.max-attempts=4",
    "deedpoll.citizen.evidence.retry-after=PT1M",
    "deedpoll.citizen.evidence.max-retry-after=PT2M"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenEvidenceAttachmentTest extends AbstractPostgresContainerTest {

    private static final String HASH = "evidence-hash-token-never-logged";
    private static final String NAME = "zq9-private-evidence-scan.pdf";
    private static final byte[] BYTES = "%PDF-1.4 citizen evidence".getBytes(StandardCharsets.US_ASCII);
    private static final int READ_TIMEOUT_MS = 750;
    private static final int LOST_MS = 2_000;
    private static final AtomicLong REFERENCES = new AtomicLong(1_710_000_000_000_000L);

    private static final StubIdam IDAM = new StubIdam();
    private static final StubS2s S2S = new StubS2s();
    private static final WireMockServer CDAM = new WireMockServer(options().dynamicPort());
    private static final WireMockServer DATA_STORE = new WireMockServer(options().dynamicPort());
    private static final String LEASED;

    static {
        IDAM.start();
        S2S.start();
        CDAM.start();
        DATA_STORE.start();
        LEASED = IDAM.accessToken();
    }

    @AfterAll
    static void stopStubs() {
        IDAM.stop();
        S2S.stop();
        CDAM.stop();
        DATA_STORE.stop();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.url", IDAM::baseUrl);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
        registry.add("idam.s2s-auth.totp-secret", () -> "AAAAAAAAAAAAAAAA");
        registry.add("idam.client.id", () -> "deed-poll-test-client");
        registry.add("idam.client.secret", () -> "not-a-real-secret");
        registry.add("idam.client.redirect_uri", () -> "http://localhost/oauth2/callback");
        registry.add("idam.system-user.username", () -> "deed-poll-system-user");
        registry.add("idam.system-user.password", () -> "not-a-real-password");
        registry.add("core_case_data.api.url", DATA_STORE::baseUrl);
        registry.add("case_document_am.url", CDAM::baseUrl);
        registry.add("spring.cloud.openfeign.client.config.case-document-am-client-api.read-timeout",
            () -> String.valueOf(READ_TIMEOUT_MS));
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private CitizenEvidenceAttachment job;
    @Autowired
    private CitizenEvidenceRepository queue;
    @Autowired
    private OwnedStaging staging;
    @Autowired
    private DeedPollService caseService;
    @Autowired
    private DeedPollRepository cases;
    @Autowired
    private DeedPollSupportingDocumentTypeRepository types;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactions;

    private final List<String> createdCases = new ArrayList<>();
    private final List<String> stages = new ArrayList<>();
    private String typeId;
    private String uid;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        IDAM.stubDefaults();
        IDAM.stubPasswordGrant();
        S2S.reset();
        S2S.lease(LEASED);
        CDAM.resetAll();
        DATA_STORE.resetAll();
        DATA_STORE.stubFor(get(urlPathMatching("/cases/[0-9]+/event-triggers/" + CaseDocumentsEvent.EVENT_ID))
            .willReturn(okJson("{\"token\": \"event-token\"}")));
        DATA_STORE.stubFor(post(urlPathMatching("/cases/[0-9]+/events")).willReturn(okJson("{}")));
        binaryAnswers(BYTES);
        var type = new DeedPollSupportingDocumentType();
        type.setName("Evidence job test " + UUID.randomUUID());
        typeId = types.saveAndFlush(type).getId();
        uid = "citizen-" + UUID.randomUUID();
        // Rows other tests left behind would be claimed first.
        jdbc.update("UPDATE deedpoll_citizen_evidence SET state = 'NeedsAttention', lease_owner = NULL, "
            + "lease_expires_at = NULL WHERE state IN ('Waiting', 'Attaching')");
        logs = new ListAppender<>();
        logs.start();
        root().addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        root().detachAppender(logs);
        for (ILoggingEvent event : logs.list) {
            assertThat(event.getFormattedMessage()).doesNotContain(HASH).doesNotContain(NAME).doesNotContain(uid);
        }
        for (String id : stages) {
            jdbc.update("DELETE FROM deedpoll_citizen_evidence WHERE stage_id = ?", id);
            jdbc.update("DELETE FROM deedpoll_stagedpayload WHERE id = ?", id);
            jdbc.update("DELETE FROM deedpoll_ownedstage WHERE id = ?", id);
        }
        createdCases.forEach(cases::deleteById);
        types.deleteById(typeId);
    }

    private static Logger root() {
        return (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    }

    @Test
    @DisplayName("an unlinked case's file waits, spending no attempt and calling nothing")
    void unlinkedCaseWaits() {
        String caseId = newCase();
        String stage = queued(caseId);

        assertThat(job.run()).isZero();

        assertThat(row(stage)).containsEntry("state", "Waiting").containsEntry("attempts", 0);
        assertThat(stageState(stage)).isEqualTo("Queued");
        assertThat(CDAM.getAllServeEvents()).isEmpty();
        assertThat(DATA_STORE.getAllServeEvents()).isEmpty();
    }

    @Test
    @DisplayName("a stage whose document type is missing needs attention, rather than waiting for ever")
    void missingTypeNeedsAttention() {
        String stage = queued(linkedCase(), UUID.randomUUID().toString());

        job.run();

        assertThat(row(stage)).containsEntry("state", "NeedsAttention")
            .containsEntry("outcome", Outcome.UNEXPECTED_STATE.name());
        assertThat(stageState(stage)).isEqualTo("Queued");
        assertThat(payloadKept(stage)).isTrue();
        assertThat(CDAM.getAllServeEvents()).isEmpty();
    }

    @Test
    @DisplayName("a clean run uploads, attaches, reads back and consumes, audited under the citizen")
    void cleanRun() {
        String caseId = linkedCase();
        String stage = queued(caseId);
        uploadAnswers();

        assertThat(job.run()).isEqualTo(1);

        assertThat(row(stage)).containsEntry("state", "Attached").containsEntry("attempts", 0);
        assertThat(stageState(stage)).isEqualTo("Consumed");
        assertThat(payloadKept(stage)).isFalse();
        assertThat(documentState(stage)).isEqualTo("Attached");
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
        CDAM.verify(1, getRequestedFor(urlPathMatching("/cases/documents/.+/binary")));
        DATA_STORE.verify(1, postRequestedFor(urlPathMatching("/cases/[0-9]+/events")));
        assertThat(jdbc.queryForObject("""
            SELECT actor_name FROM deedpoll_audit_event
             WHERE action = 'DOCUMENT_UPLOADED' AND case_id = ? AND actor_id = ?
            """, String.class, caseId, uid)).isEqualTo("Citizen");
        assertThat(job.run()).isZero();
    }

    @Test
    @DisplayName("evidence for a request to the court is attached on the case under its own type")
    void courtConsiderationEvidenceAttachedUnderItsType() {
        EvidenceField court = EvidenceField.COURT_CONSIDERATION;
        // V69 seeds the type; other tests in this database clear the document types, so put it back if they did.
        jdbc.update("""
            INSERT INTO deedpoll_supportingdocumenttype ("id", "name", "applicableMaritalStatuses", "applicableTypes")
            VALUES (?, 'Evidence for a request to the court', ARRAY[]::integer[], ARRAY[]::integer[])
            ON CONFLICT DO NOTHING""", court.documentTypeId());
        String caseId = linkedCase();
        String stage = queued(caseId, court.documentTypeId(), court);
        uploadAnswers();

        assertThat(job.run()).isEqualTo(1);

        assertThat(row(stage)).containsEntry("state", "Attached");
        assertThat(documentState(stage)).isEqualTo("Attached");
        assertThat(jdbc.queryForObject("""
            SELECT t.name FROM deedpoll_supportingdocument d
              JOIN deedpoll_ownedstage s ON s."documentId" = d.id
              JOIN deedpoll_supportingdocumenttype t ON t.id = d."documentTypeId" WHERE s.id = ?
            """, String.class, stage)).isEqualTo("Evidence for a request to the court");
    }

    @Test
    @DisplayName("CDAM timing out on both sends needs attention, with no third send ever")
    void twoLostUploads() {
        String caseId = linkedCase();
        String stage = queued(caseId);
        CDAM.stubFor(post(urlPathEqualTo("/cases/documents")).willReturn(uploadAnswer().withFixedDelay(LOST_MS)));

        job.run();

        assertThat(row(stage)).containsEntry("state", "NeedsAttention")
            .containsEntry("outcome", Outcome.UPLOAD_UNCERTAIN.name());
        assertThat(documentState(stage)).isEqualTo("UploadUncertain");
        assertThat(payloadKept(stage)).isTrue();
        makeDue(stage);
        job.run();
        CDAM.verify(2, postRequestedFor(urlPathEqualTo("/cases/documents")));
    }

    @Test
    @DisplayName("CDAM refusing the upload needs attention at once, without spending attempts")
    void refusedUpload() {
        String caseId = linkedCase();
        String stage = queued(caseId);
        CDAM.stubFor(post(urlPathEqualTo("/cases/documents")).willReturn(aResponse().withStatus(400)));

        job.run();

        assertThat(row(stage)).containsEntry("state", "NeedsAttention").containsEntry("attempts", 0)
            .containsEntry("outcome", Outcome.STORAGE_FAILED.name());
        assertThat(documentState(stage)).isEqualTo("Failed");
        assertThat(payloadKept(stage)).isTrue();
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
    }

    @Test
    @DisplayName("an attach that fails is retried by the event alone, never sending the file again")
    void failedAttachIsRetriedAlone() {
        String caseId = linkedCase();
        final String stage = queued(caseId);
        uploadAnswers();
        DATA_STORE.stubFor(post(urlPathMatching("/cases/[0-9]+/events")).willReturn(aResponse().withStatus(500)));

        job.run();

        assertThat(row(stage)).containsEntry("state", "Waiting").containsEntry("attempts", 1);
        assertThat(documentState(stage)).isEqualTo("AttachUncertain");

        DATA_STORE.stubFor(post(urlPathMatching("/cases/[0-9]+/events")).willReturn(okJson("{}")));
        makeDue(stage);
        assertThat(job.run()).isEqualTo(1);

        assertThat(row(stage)).containsEntry("state", "Attached");
        assertThat(stageState(stage)).isEqualTo("Consumed");
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
    }

    @Test
    @DisplayName("an event that never reached CCD keeps the upload, and the next attempt attaches it")
    void unsubmittedAttachKeepsTheUpload() {
        String caseId = linkedCase();
        final String stage = queued(caseId);
        uploadAnswers();
        DATA_STORE.stubFor(get(urlPathMatching("/cases/[0-9]+/event-triggers/" + CaseDocumentsEvent.EVENT_ID))
            .inScenario("start").whenScenarioStateIs(Scenario.STARTED).willSetStateTo("up")
            .willReturn(aResponse().withStatus(503)));
        DATA_STORE.stubFor(get(urlPathMatching("/cases/[0-9]+/event-triggers/" + CaseDocumentsEvent.EVENT_ID))
            .inScenario("start").whenScenarioStateIs("up").willReturn(okJson("{\"token\": \"event-token\"}")));

        job.run();

        assertThat(row(stage)).containsEntry("state", "Waiting").containsEntry("attempts", 1);
        assertThat(documentState(stage)).isEqualTo("Uploaded");

        makeDue(stage);
        assertThat(job.run()).isEqualTo(1);
        assertThat(stageState(stage)).isEqualTo("Consumed");
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
    }

    @Test
    @DisplayName("a run stops at its first temporary outcome")
    void stopsAtTheFirstTemporaryOutcome() {
        final String first = queued(linkedCase());
        final String second = queued(linkedCase());
        uploadAnswers();
        DATA_STORE.stubFor(post(urlPathMatching("/cases/[0-9]+/events")).willReturn(aResponse().withStatus(500)));

        job.run();

        assertThat(row(first)).containsEntry("state", "Waiting").containsEntry("attempts", 1);
        assertThat(row(second)).containsEntry("state", "Waiting").containsEntry("attempts", 0);
        assertThat(stageState(second)).isEqualTo("Queued");
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
    }

    @Test
    @DisplayName("temporary outcomes back off by the attempts, capped, and the last attempt needs attention")
    void backOffAndCap() {
        assertThat(CitizenEvidenceAttachment.backOff(1, Duration.ofMinutes(1), Duration.ofHours(1)))
            .isEqualTo(Duration.ofMinutes(1));
        assertThat(CitizenEvidenceAttachment.backOff(14, Duration.ofMinutes(1), Duration.ofHours(1)))
            .isEqualTo(Duration.ofMinutes(14));
        assertThat(CitizenEvidenceAttachment.backOff(60, Duration.ofMinutes(1), Duration.ofHours(1)))
            .isEqualTo(Duration.ofHours(1));
        assertThat(CitizenEvidenceAttachment.backOff(Integer.MAX_VALUE, Duration.ofMinutes(1), Duration.ofHours(1)))
            .isEqualTo(Duration.ofHours(1));

        final String stage = queued(linkedCase());
        uploadAnswers();
        DATA_STORE.stubFor(post(urlPathMatching("/cases/[0-9]+/events")).willReturn(aResponse().withStatus(500)));

        // Configured here: retry-after one minute, capped at two, four attempts.
        Instant before = Instant.now();
        job.run();
        assertThat(nextAttempt(stage)).isBetween(before.plusSeconds(55), before.plusSeconds(65));
        makeDue(stage);
        before = Instant.now();
        job.run();
        assertThat(nextAttempt(stage)).isBetween(before.plusSeconds(115), before.plusSeconds(125));
        makeDue(stage);
        before = Instant.now();
        job.run();
        assertThat(row(stage)).containsEntry("attempts", 3);
        assertThat(nextAttempt(stage)).isBetween(before.plusSeconds(115), before.plusSeconds(125));
        makeDue(stage);
        job.run();

        assertThat(row(stage)).containsEntry("state", "NeedsAttention").containsEntry("attempts", 4)
            .containsEntry("outcome", Outcome.ATTEMPTS_EXHAUSTED.name());
        assertThat(payloadKept(stage)).isTrue();
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
    }

    @Test
    @DisplayName("a lease that expired mid-send is treated as an uncertain upload and never sent again")
    void leaseExpiredMidSend() {
        String stage = queued(linkedCase());
        var file = staging.reserveQueued(stage);
        jdbc.update("UPDATE deedpoll_supportingdocument SET \"storageUploadAttempts\" = 1 WHERE id = ?",
            file.documentId());
        expireLease(stage);

        job.run();

        assertThat(row(stage)).containsEntry("state", "NeedsAttention")
            .containsEntry("outcome", Outcome.UPLOAD_UNCERTAIN.name());
        assertThat(payloadKept(stage)).isTrue();
        assertThat(CDAM.getAllServeEvents()).isEmpty();
    }

    @Test
    @DisplayName("a lease that expired before any send is promoted afresh from the reserved row")
    void leaseExpiredBeforeSending() {
        String stage = queued(linkedCase());
        staging.reserveQueued(stage);
        expireLease(stage);
        uploadAnswers();

        assertThat(job.run()).isEqualTo(1);

        assertThat(stageState(stage)).isEqualTo("Consumed");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM deedpoll_supportingdocument WHERE \"deedPollId\" = "
            + "(SELECT \"caseId\" FROM deedpoll_ownedstage WHERE id = ?)", Integer.class, stage)).isEqualTo(1);
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
    }

    @Test
    @DisplayName("two pods racing one row: one claims it, and the file is sent once")
    void twoPodsRace() throws Exception {
        String stage = queued(linkedCase());
        uploadAnswers();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<Integer>> runs = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                runs.add(executor.submit(() -> {
                    start.await();
                    return job.run();
                }));
            }
            start.countDown();
            int attached = 0;
            for (Future<Integer> run : runs) {
                attached += run.get(30, TimeUnit.SECONDS);
            }
            assertThat(attached).isEqualTo(1);
        }
        assertThat(row(stage)).containsEntry("state", "Attached");
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));

        UUID winner = UUID.randomUUID();
        makeDue(stage);
        jdbc.update("UPDATE deedpoll_citizen_evidence SET state = 'Waiting' WHERE stage_id = ?", stage);
        assertThat(queue.claimNext(winner, Duration.ofMinutes(5))).isPresent();
        assertThat(queue.claimNext(UUID.randomUUID(), Duration.ofMinutes(5))).isEmpty();
    }

    @Test
    @DisplayName("needing attention is one WARN per row and one case note per case per run")
    void warnAndNotePerCase() {
        String caseId = linkedCase();
        String first = queued(caseId);
        final String second = queued(caseId);
        CDAM.stubFor(post(urlPathEqualTo("/cases/documents")).willReturn(aResponse().withStatus(400)));

        job.run();

        assertThat(row(first)).containsEntry("state", "NeedsAttention");
        assertThat(row(second)).containsEntry("state", "NeedsAttention");
        List<String> warnings = logs.list.stream()
            .filter(event -> event.getLoggerName().equals(CitizenEvidenceAttachment.class.getName()))
            .filter(event -> event.getLevel() == Level.WARN)
            .map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(warnings).containsExactlyInAnyOrder(
            "Citizen evidence " + row(first).get("id") + " needs attention: STORAGE_FAILED",
            "Citizen evidence " + row(second).get("id") + " needs attention: STORAGE_FAILED");
        assertThat(jdbc.queryForList("SELECT note FROM deedpoll_notes WHERE \"deedPollId\" = ?", String.class, caseId))
            .containsExactly("2 files the applicant uploaded could not be attached to this case automatically. "
                + "They are kept and can be retried.");
        assertThat(CitizenEvidenceAttachment.noteText(1)).startsWith("1 file the applicant uploaded");
    }

    @Test
    @DisplayName("a note owed by a run that stopped before writing it is written by the next run, once")
    void owedNoteSurvivesARestart() {
        // A pod that committed NeedsAttention and stopped before its note: the row is owed one, and no note exists.
        String caseId = linkedCase();
        String stage = queued(caseId);
        jdbc.update("UPDATE deedpoll_citizen_evidence SET state = 'NeedsAttention', outcome = 'STORAGE_FAILED' "
            + "WHERE stage_id = ?", stage);

        job.run();
        job.run();

        assertThat(jdbc.queryForList("SELECT note FROM deedpoll_notes WHERE \"deedPollId\" = ?", String.class, caseId))
            .containsExactly("1 file the applicant uploaded could not be attached to this case automatically. "
                + "It is kept and can be retried.");
        assertThat(jdbc.queryForObject("SELECT noted_at IS NOT NULL FROM deedpoll_citizen_evidence WHERE stage_id = ?",
            Boolean.class, stage)).isTrue();
    }

    @Test
    @DisplayName("bytes that read back different need attention, and the payload is kept")
    void readBackMismatchKeepsTheBytes() {
        final String stage = queued(linkedCase());
        uploadAnswers();
        binaryAnswers("%PDF-1.4 something else".getBytes(StandardCharsets.US_ASCII));

        job.run();

        assertThat(row(stage)).containsEntry("state", "NeedsAttention")
            .containsEntry("outcome", Outcome.READ_BACK_MISMATCH.name());
        assertThat(stageState(stage)).isEqualTo("Promoting");
        assertThat(payloadKept(stage)).isTrue();
        assertThat(documentState(stage)).isEqualTo("Attached");
    }

    @Test
    @DisplayName("an unreadable store is temporary, and the next attempt reads back without resending")
    void unreadableReadBackIsTemporary() {
        final String stage = queued(linkedCase());
        uploadAnswers();
        CDAM.stubFor(get(urlPathMatching("/cases/documents/.+/binary")).willReturn(aResponse().withStatus(503)));

        job.run();

        assertThat(row(stage)).containsEntry("state", "Waiting").containsEntry("attempts", 1);
        binaryAnswers(BYTES);
        makeDue(stage);
        assertThat(job.run()).isEqualTo(1);
        assertThat(stageState(stage)).isEqualTo("Consumed");
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
        DATA_STORE.verify(1, postRequestedFor(urlPathMatching("/cases/[0-9]+/events")));
    }

    @Test
    @DisplayName("staff retry: an exhausted attach goes back to Waiting, audited, and attaches without a second upload")
    void retryAfterExhaustedAttach() throws Exception {
        final String caseId = linkedCase();
        final String stage = queued(caseId);
        uploadAnswers();
        DATA_STORE.stubFor(post(urlPathMatching("/cases/[0-9]+/events")).willReturn(aResponse().withStatus(500)));
        for (int run = 0; run < 4; run++) {
            makeDue(stage);
            job.run();
        }
        assertThat(row(stage)).containsEntry("state", "NeedsAttention")
            .containsEntry("outcome", Outcome.ATTEMPTS_EXHAUSTED.name());
        assertThat(documentState(stage)).isEqualTo("AttachUncertain");
        String id = row(stage).get("id").toString();

        asStaff("caseworker-deedpoll-team-leader");
        retry(id).andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(id))
            .andExpect(jsonPath("$.caseId").value(caseId))
            .andExpect(jsonPath("$.state").value("Waiting"))
            .andExpect(jsonPath("$.attempts").value(0))
            .andExpect(jsonPath("$.outcome").doesNotExist());
        assertThat(jdbc.queryForMap("""
            SELECT entity_type, case_id, actor_id FROM deedpoll_audit_event
             WHERE action = 'CITIZEN_EVIDENCE_RETRIED' AND entity_id = ?
            """, id)).containsEntry("entity_type", "CitizenEvidence").containsEntry("case_id", caseId)
            .containsEntry("actor_id", StubIdam.SUBJECT);
        retry(id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_NEEDING_ATTENTION"));

        DATA_STORE.stubFor(post(urlPathMatching("/cases/[0-9]+/events")).willReturn(okJson("{}")));
        IDAM.stubDefaults();
        assertThat(job.run()).isEqualTo(1);
        assertThat(stageState(stage)).isEqualTo("Consumed");
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
    }

    @Test
    @DisplayName("staff retry: a stage never promoted may be retried")
    void retryNeverPromoted() throws Exception {
        String stage = queued(newCase());
        jdbc.update("UPDATE deedpoll_citizen_evidence SET state = 'NeedsAttention', outcome = 'UNEXPECTED_STATE' "
            + "WHERE stage_id = ?", stage);

        asStaff("caseworker-deedpoll-team-leader");
        retry(row(stage).get("id").toString()).andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("Waiting"));
        assertThat(stageState(stage)).isEqualTo("Queued");
    }

    @Test
    @DisplayName("staff retry: a promoted stage whose upload was never claimed may be retried, and is sent once")
    void retryPromotedNeverSent() throws Exception {
        String stage = queued(linkedCase());
        staging.reserveQueued(stage);
        assertThat(documentState(stage)).isEqualTo("UploadPending");
        jdbc.update("UPDATE deedpoll_citizen_evidence SET state = 'NeedsAttention', outcome = 'ATTEMPTS_EXHAUSTED', "
            + "lease_owner = NULL, lease_expires_at = NULL WHERE stage_id = ?", stage);

        asStaff("caseworker-deedpoll-team-leader");
        retry(row(stage).get("id").toString()).andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("Waiting"));

        uploadAnswers();
        assertThat(job.run()).isEqualTo(1);
        assertThat(stageState(stage)).isEqualTo("Consumed");
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
    }

    @Test
    @DisplayName("staff retry: an attached file whose read-back ran out of tries is read back again, never resent")
    void retryExhaustedReadBack() throws Exception {
        final String stage = queued(linkedCase());
        uploadAnswers();
        CDAM.stubFor(get(urlPathMatching("/cases/documents/.+/binary")).willReturn(aResponse().withStatus(503)));
        job.run();
        assertThat(documentState(stage)).isEqualTo("Attached");
        assertThat(stageState(stage)).isEqualTo("Promoting");
        jdbc.update("UPDATE deedpoll_citizen_evidence SET state = 'NeedsAttention', outcome = 'ATTEMPTS_EXHAUSTED', "
            + "lease_owner = NULL, lease_expires_at = NULL WHERE stage_id = ?", stage);

        asStaff("caseworker-deedpoll-team-leader");
        retry(row(stage).get("id").toString()).andExpect(status().isOk())
            .andExpect(jsonPath("$.state").value("Waiting"));

        binaryAnswers(BYTES);
        assertThat(job.run()).isEqualTo(1);
        assertThat(stageState(stage)).isEqualTo("Consumed");
        CDAM.verify(1, postRequestedFor(urlPathEqualTo("/cases/documents")));
        DATA_STORE.verify(1, postRequestedFor(urlPathMatching("/cases/[0-9]+/events")));
    }

    @Test
    @DisplayName("staff retry: a refused upload or a read-back mismatch needs investigation, and nothing moves")
    void retryRefusedWhenUnsafe() throws Exception {
        String refused = queued(linkedCase());
        CDAM.stubFor(post(urlPathEqualTo("/cases/documents")).willReturn(aResponse().withStatus(400)));
        job.run();
        assertThat(documentState(refused)).isEqualTo("Failed");

        CDAM.resetAll();
        final String mismatch = queued(linkedCase());
        uploadAnswers();
        binaryAnswers("%PDF-1.4 something else".getBytes(StandardCharsets.US_ASCII));
        job.run();
        assertThat(row(mismatch)).containsEntry("outcome", Outcome.READ_BACK_MISMATCH.name());

        asStaff("caseworker-deedpoll-team-leader");
        for (String stage : List.of(refused, mismatch)) {
            Map<String, Object> before = row(stage);
            retry(before.get("id").toString()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NEEDS_INVESTIGATION"))
                .andExpect(jsonPath("$.error").value(org.hamcrest.Matchers.containsString("CDAM-RECOVERY")));
            assertThat(row(stage)).isEqualTo(before);
        }
    }

    @Test
    @DisplayName("staff retry: the statement itself refuses a document no longer safe, whatever was read first")
    void retryStatementRepeatsTheRule() {
        final String stage = queued(linkedCase());
        uploadAnswers();
        CDAM.stubFor(get(urlPathMatching("/cases/documents/.+/binary")).willReturn(aResponse().withStatus(503)));
        DATA_STORE.stubFor(post(urlPathMatching("/cases/[0-9]+/events")).willReturn(aResponse().withStatus(503)));
        job.run();
        assertThat(documentState(stage)).as("only the attach is missing").isIn("Uploaded", "AttachUncertain");
        jdbc.update("UPDATE deedpoll_citizen_evidence SET state = 'NeedsAttention' WHERE stage_id = ?", stage);
        UUID id = (UUID) row(stage).get("id");

        for (String unsafe : List.of("Failed", "UploadUncertain", "Attached", "UploadPending")) {
            jdbc.update("""
                UPDATE deedpoll_supportingdocument SET "storageState" = ?, "cdamHashToken" = NULL
                 WHERE id = (SELECT "documentId" FROM deedpoll_ownedstage WHERE id = ?)
                """, unsafe, stage);
            Boolean moved = transactions.execute(status -> queue.retry(id));
            assertThat(moved).as(unsafe).isFalse();
            assertThat(row(stage)).containsEntry("state", "NeedsAttention");
        }
    }

    @Test
    @DisplayName("staff retry: REPAIR_CCD only, a token required, and an unknown id is 404")
    void retryGate() throws Exception {
        String stage = queued(newCase());
        jdbc.update("UPDATE deedpoll_citizen_evidence SET state = 'NeedsAttention' WHERE stage_id = ?", stage);
        String id = row(stage).get("id").toString();

        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .post("/caseworker/citizen-evidence/" + id + "/retry")).andExpect(status().isUnauthorized());
        asStaff("caseworker-deedpoll");
        retry(id).andExpect(status().isForbidden());
        assertThat(row(stage)).containsEntry("state", "NeedsAttention");

        asStaff("caseworker-deedpoll-team-leader");
        retry(UUID.randomUUID().toString()).andExpect(status().isNotFound());
        retry("not-an-id").andExpect(status().isNotFound());
    }

    private void asStaff(String role) {
        IDAM.stubUserInfo(StubIdam.SUBJECT, "A Team Leader", List.of(role));
    }

    private ResultActions retry(String id) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .post("/caseworker/citizen-evidence/" + id + "/retry")
            .header("Authorization", "Bearer " + IDAM.accessToken(claims -> claims.subject(StubIdam.SUBJECT))));
    }

    // --- fixtures ------------------------------------------------------------------------------------------------

    private String newCase() {
        String id = caseService.createDeedPoll(DeedPollPatch.of(Map.of("dateReceived", "2026-12-01T00:00:00.000Z")))
            .deedPoll().getId();
        createdCases.add(id);
        return id;
    }

    private String linkedCase() {
        String id = newCase();
        String reference = String.valueOf(REFERENCES.incrementAndGet());
        transactions.executeWithoutResult(status -> cases.bindCcdCaseReference(id, reference));
        return id;
    }

    /**
     * A submitted draft's file as submit leaves it: a {@code Queued} stage with its payload and a waiting row.
     */
    private String queued(String caseId) {
        return queued(caseId, typeId);
    }

    private String queued(String caseId, String documentTypeId) {
        return queued(caseId, documentTypeId, EvidenceField.SUPPORTING_DOCUMENTS);
    }

    private String queued(String caseId, String documentTypeId, EvidenceField field) {
        String id = UUID.randomUUID().toString();
        stages.add(id);
        String checksum = StagedPayloads.checksum(BYTES);
        jdbc.update("INSERT INTO deedpoll_stagedpayload (id, content, \"sizeBytes\", checksum) VALUES (?, ?, ?, ?)",
            id, BYTES, BYTES.length, checksum);
        jdbc.update("""
            INSERT INTO deedpoll_ownedstage
              (id, "ownerKind", "ownerId", subject, "operationId", "originalName", "mimeType", "sizeBytes",
               checksum, "createdOn", "expiresOn", state, field, "caseId", "documentTypeId")
            VALUES (?, 'DRAFT', ?, ?, ?, ?, 'application/pdf', ?, ?, CURRENT_TIMESTAMP,
                    CURRENT_TIMESTAMP + interval '90 days', 'Queued', ?, ?, ?)
            """, id, UUID.randomUUID().toString(), uid, UUID.randomUUID(), NAME, BYTES.length, checksum,
            field.wireName(), caseId, documentTypeId);
        jdbc.update("""
            INSERT INTO deedpoll_citizen_evidence (id, stage_id, case_id, next_attempt_at)
            VALUES (gen_random_uuid(), ?, ?, now() - interval '1 second')
            """, id, caseId);
        return id;
    }

    private Map<String, Object> row(String stage) {
        return jdbc.queryForMap("SELECT id, state, attempts, outcome FROM deedpoll_citizen_evidence "
            + "WHERE stage_id = ?", stage);
    }

    private Instant nextAttempt(String stage) {
        return jdbc.queryForObject("SELECT next_attempt_at FROM deedpoll_citizen_evidence WHERE stage_id = ?",
            Timestamp.class, stage).toInstant();
    }

    private void makeDue(String stage) {
        jdbc.update("UPDATE deedpoll_citizen_evidence SET next_attempt_at = now() - interval '1 second' "
            + "WHERE stage_id = ?", stage);
    }

    private void expireLease(String stage) {
        jdbc.update("""
            UPDATE deedpoll_citizen_evidence SET state = 'Attaching', lease_owner = ?,
                   lease_expires_at = now() - interval '1 second' WHERE stage_id = ?
            """, UUID.randomUUID(), stage);
    }

    private String stageState(String stage) {
        return jdbc.queryForObject("SELECT state FROM deedpoll_ownedstage WHERE id = ?", String.class, stage);
    }

    private boolean payloadKept(String stage) {
        return jdbc.queryForObject("SELECT count(*) FROM deedpoll_stagedpayload WHERE id = ?", Integer.class,
            stage) == 1;
    }

    private String documentState(String stage) {
        return jdbc.queryForObject("""
            SELECT d."storageState" FROM deedpoll_supportingdocument d
              JOIN deedpoll_ownedstage s ON s."documentId" = d.id WHERE s.id = ?
            """, String.class, stage);
    }

    private void uploadAnswers() {
        CDAM.stubFor(post(urlPathEqualTo("/cases/documents")).willReturn(uploadAnswer()));
    }

    private static ResponseDefinitionBuilder uploadAnswer() {
        String href = CDAM.baseUrl() + "/cases/documents/" + UUID.randomUUID();
        return okJson("""
            {"documents": [{
              "originalDocumentName": "evidence.pdf",
              "mimeType": "application/pdf",
              "hashToken": "%s",
              "_links": {"self": {"href": "%s"}, "binary": {"href": "%s/binary"}}
            }]}
            """.formatted(HASH, href, href));
    }

    private static void binaryAnswers(byte[] bytes) {
        CDAM.stubFor(get(urlPathMatching("/cases/documents/.+/binary"))
            .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/pdf").withBody(bytes)));
    }
}
