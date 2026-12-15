package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPaymentGate;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.StandInPayments;
import uk.gov.hmcts.reform.deedpoll.domain.mi.StageInterval;
import uk.gov.hmcts.reform.deedpoll.domain.mi.StageTimings;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The citizen's dashboard list (plan 20261214, Task 2): {@code GET /citizen/applications} with and without
 * {@code include=submitted}, through the full chain and PostgreSQL.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenDashboardListTest extends CitizenSubmitTestBase {

    private static final String SUBMITTED = PATH + "?include=submitted";
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);

    /** Every property a dashboard line has, and nothing else. */
    private static final Set<String> LINE_KEYS = Set.of("id", "kind", "title", "status", "action", "started_at",
        "updated_at", "expires_at", "submitted_at", "reference", "deletable", "paid", "next_step");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
        registry.add("deedpoll.citizen.payment.stand-in", () -> "true");
    }

    @Autowired
    private StandInPayments payments;

    @MockitoSpyBean
    private StageTimings timings;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM deedpoll_deletion_request");
        jdbc.update("DELETE FROM deedpoll_citizen_submission");
        jdbc.update("DELETE FROM deedpoll_citizen_payment");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        jdbc.update("DELETE FROM deedpoll_deedpoll");
    }

    // --- fixtures -------------------------------------------------------------------------------------------------

    /** Submits a complete draft through the real submit, paid by the stand-in; answers the case's reference. */
    private String submitThroughTheService(UUID draft) throws Exception {
        payments.recordPayment(uid, draft, new StandInPayments.Recorded("stand-in-" + draft, true,
            StandInPaymentGate.STAND_IN_FEE_PENCE, "GBP", Instant.parse("2026-12-07T10:00:00Z")));
        String body = mvc.perform(as(post(PATH + "/" + draft + "/submit"))).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.reference");
    }

    /**
     * A case and its submission row written directly, for the caller unless {@code owner} says otherwise.
     */
    private String submittedCase(UUID draftId, String owner, String type, String state, String reference,
                                 Instant submittedAt) {
        String caseId = UUID.randomUUID().toString();
        jdbc.update("""
            INSERT INTO deedpoll_deedpoll (id, "modifiedOn", type, state, "displayReference", "newForename",
                "newSurname")
            VALUES (?, now(), ?::"DeedPollType", ?::"DeedPollState", ?, 'Robin', 'Ash')
            """, caseId, type, state, reference);
        jdbc.update("""
            INSERT INTO deedpoll_citizen_submission (draft_id, owner_uid, deed_poll_id, reference, payment_reference,
                payment_amount_pence, payment_currency, payment_taken_at, payment_stand_in, submitted_at)
            VALUES (?, ?, ?, ?, ?, 4200, 'GBP', now(), true, ?)
            """, draftId, owner, caseId, reference, "ref-" + UUID.randomUUID(), Timestamp.from(submittedAt));
        return caseId;
    }

    private void payment(UUID draft, String status, Instant createdAt) {
        boolean created = !"creating".equals(status) && !"not_created".equals(status);
        jdbc.update("INSERT INTO deedpoll_citizen_payment (id, owner_uid, draft_id, reference, govuk_payment_id, "
                + "amount_pence, status, created_at) VALUES (?, ?, ?, ?, ?, 4200, ?, ?)", UUID.randomUUID(), uid, draft,
            "DP-" + UUID.randomUUID(), created ? "pay-" + UUID.randomUUID() : null, status, Timestamp.from(createdAt));
    }

    private void updatedAt(UUID draft, Instant at) {
        jdbc.update("UPDATE deedpoll_citizen_application SET updated_at = ? WHERE id = ?", Timestamp.from(at), draft);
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

    private String list(String path) throws Exception {
        return mvc.perform(as(get(path))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private static List<Map<String, Object>> lines(String body) {
        return JsonPath.read(body, "$");
    }

    private static Map<String, Object> line(String body, UUID id) {
        return lines(body).stream().filter(line -> id.toString().equals(line.get("id"))).findFirst().orElseThrow();
    }

    private static List<String> ids(String body) {
        return lines(body).stream().map(line -> (String) line.get("id")).toList();
    }

    private static ObjectNode named(String journeyType, String forename, String middleName, String surname) {
        ObjectNode answers = JSON.createObjectNode();
        if (journeyType != null) {
            answers.put("journeytype_radios_1", journeyType);
        }
        return withName(answers, "ajnewname_text_", forename, middleName, surname);
    }

    /** A minor's draft, its new name under the minor journey's own fields. */
    private static ObjectNode minorNamed(String forename, String middleName, String surname) {
        return withName(named("Minor", null, null, null), "minorsnewname_text_", forename, middleName, surname);
    }

    private static ObjectNode withName(ObjectNode answers, String prefix, String forename, String middleName,
                                       String surname) {
        if (forename != null) {
            answers.put(prefix + "1", forename);
        }
        if (middleName != null) {
            answers.put(prefix + "2", middleName);
        }
        if (surname != null) {
            answers.put(prefix + "3", surname);
        }
        return answers;
    }

    // --- the default list, as an existing client reads it -----------------------------------------------------------

    @Test
    @DisplayName("without include the list is the caller's unsubmitted drafts only, the three old fields unchanged")
    void defaultListUnchanged() throws Exception {
        UUID older = createDraft(named("Adult", "Ann", null, "Lee"));
        UUID newer = createDraft(JSON.createObjectNode());
        UUID submitted = createDraft(completeAnswers());
        updatedAt(older, Instant.parse("2026-12-01T09:00:00Z"));
        updatedAt(newer, Instant.parse("2026-12-02T09:00:00Z"));
        submitThroughTheService(submitted);

        String body = list(PATH);

        assertThat(ids(body)).containsExactly(newer.toString(), older.toString());
        Map<String, Object> stored = jdbc.queryForMap("SELECT updated_at, expires_at FROM "
            + "deedpoll_citizen_application WHERE id = ?", older);
        Map<String, Object> line = line(body, older);
        assertThat(Instant.parse((String) line.get("updated_at")))
            .isEqualTo(((Timestamp) stored.get("updated_at")).toInstant());
        assertThat(Instant.parse((String) line.get("expires_at")))
            .isEqualTo(((Timestamp) stored.get("expires_at")).toInstant());
        assertThat(line.keySet()).containsExactlyInAnyOrderElementsOf(LINE_KEYS);
        assertThat(line).containsEntry("status", "IN_PROGRESS").containsEntry("action", "CONTINUE")
            .containsEntry("submitted_at", null).containsEntry("reference", null);
        assertThat(line.get("started_at")).isNotNull();
    }

    @Test
    @DisplayName("include=submitted lists at most 100 submitted applications, the newest; the oldest is left out")
    void submittedCappedAtOneHundred() throws Exception {
        Instant base = Instant.parse("2026-12-01T09:00:00Z");
        UUID oldest = UUID.randomUUID();
        submittedCase(oldest, uid, "Adult", "Received", "KBDP-CAP-0", base);
        for (int i = 1; i <= 100; i++) {
            submittedCase(UUID.randomUUID(), uid, "Adult", "Received", "KBDP-CAP-" + i, base.plusSeconds(i));
        }

        List<String> listed = ids(list(SUBMITTED));

        assertThat(listed).hasSize(100).doesNotContain(oldest.toString());
    }

    @Test
    @DisplayName("include takes only submitted; any other value is a 400 naming include")
    void includeIsChecked() throws Exception {
        for (String value : List.of("drafts", "", "SUBMITTED", "submitted,drafts")) {
            mvc.perform(as(get(PATH).param("include", value))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("include"));
        }
    }

    // --- submitted applications ------------------------------------------------------------------------------------

    @Test
    @DisplayName("include=submitted lists a submitted application with its reference, status and no draft dates")
    void submittedApplicationListed() throws Exception {
        UUID draft = createDraft(completeAnswers());
        String reference = submitThroughTheService(draft);

        Map<String, Object> line = line(list(SUBMITTED), draft);

        assertThat(line.keySet()).containsExactlyInAnyOrderElementsOf(LINE_KEYS);
        assertThat(line).containsEntry("reference", reference).containsEntry("status", "RECEIVED")
            .containsEntry("action", "NONE").containsEntry("kind", "adult")
            .containsEntry("title", "Alexandra Okonkwo").containsEntry("updated_at", null)
            .containsEntry("expires_at", null).containsEntry("deletable", false).containsEntry("paid", false);
        assertThat(line.get("submitted_at")).isNotNull();
        Timestamp created = jdbc.queryForObject("SELECT created_at FROM deedpoll_citizen_application WHERE id = ?",
            Timestamp.class, draft);
        assertThat(Instant.parse((String) line.get("started_at"))).isEqualTo(created.toInstant());
    }

    @Test
    @DisplayName("a submitted application's status follows its case, the confirmation wait first")
    void statusFollowsTheCase() throws Exception {
        UUID draft = UUID.randomUUID();
        String caseId = submittedCase(draft, uid, "Adult", "AwaitingSignature", "KBDP-1", Instant.now());
        assertThat(line(list(SUBMITTED), draft)).containsEntry("status", "SIGNATURE_NEEDED");

        jdbc.update("UPDATE deedpoll_deedpoll SET \"awaitingConfirmationSince\" = now() WHERE id = ?", caseId);
        assertThat(line(list(SUBMITTED), draft)).containsEntry("status", "CONFIRMATION_NEEDED");
    }

    @Test
    @DisplayName("started_at is null once a submitted application's draft has expired or gone")
    void startedAtNullAfterTheDraftExpires() throws Exception {
        UUID draft = createDraft(completeAnswers());
        submitThroughTheService(draft);
        jdbc.update("UPDATE deedpoll_citizen_application SET expires_at = now() - interval '1 minute'");
        assertThat(line(list(SUBMITTED), draft)).containsEntry("started_at", null);

        UUID gone = UUID.randomUUID();
        submittedCase(gone, uid, "Adult", "Received", "KBDP-2", Instant.now());
        assertThat(line(list(SUBMITTED), gone)).containsEntry("started_at", null);
    }

    @Test
    @DisplayName("another citizen's drafts and submitted applications are absent")
    void anotherCitizensAbsent() throws Exception {
        final String me = uid;
        signIn("citizen-" + UUID.randomUUID());
        createDraft(JSON.createObjectNode());
        submittedCase(UUID.randomUUID(), uid, "Adult", "Received", "KBDP-3", Instant.now());
        signIn(me);
        UUID mine = createDraft(JSON.createObjectNode());

        assertThat(ids(list(SUBMITTED))).containsExactly(mine.toString());
    }

    @Test
    @DisplayName("an expired draft is absent from both lists")
    void expiredDraftAbsent() throws Exception {
        UUID draft = createDraft(JSON.createObjectNode());
        jdbc.update("UPDATE deedpoll_citizen_application SET expires_at = now() - interval '1 minute' WHERE id = ?",
            draft);

        assertThat(lines(list(PATH))).isEmpty();
        assertThat(lines(list(SUBMITTED))).isEmpty();
    }

    @Test
    @DisplayName("a case under a deletion request is absent, and back once the request is removed")
    void fencedCaseAbsentUntilRestored() throws Exception {
        UUID draft = UUID.randomUUID();
        String caseId = submittedCase(draft, uid, "Adult", "Received", "KBDP-4", Instant.now());
        fence(caseId);
        assertThat(lines(list(SUBMITTED))).isEmpty();

        jdbc.update("DELETE FROM deedpoll_deletion_request WHERE case_id = ?", caseId);
        assertThat(ids(list(SUBMITTED))).containsExactly(draft.toString());
    }

    @Test
    @DisplayName("a deleted case's application is absent: its submission row went with it")
    void deletedCaseAbsent() throws Exception {
        String caseId = submittedCase(UUID.randomUUID(), uid, "Adult", "Received", "KBDP-5", Instant.now());
        jdbc.update("DELETE FROM deedpoll_deedpoll WHERE id = ?", caseId);

        assertThat(lines(list(SUBMITTED))).isEmpty();
    }

    @Test
    @DisplayName("drafts and submitted applications are newest first by updated_at or submitted_at")
    void ordering() throws Exception {
        UUID oldDraft = createDraft(JSON.createObjectNode());
        UUID newDraft = createDraft(JSON.createObjectNode());
        updatedAt(oldDraft, Instant.parse("2026-12-01T09:00:00Z"));
        updatedAt(newDraft, Instant.parse("2026-12-05T09:00:00Z"));
        UUID middle = UUID.randomUUID();
        UUID newest = UUID.randomUUID();
        UUID oldest = UUID.randomUUID();
        submittedCase(middle, uid, "Adult", "Received", "KBDP-6", Instant.parse("2026-12-03T09:00:00Z"));
        submittedCase(newest, uid, "Adult", "Received", "KBDP-7", Instant.parse("2026-12-06T09:00:00Z"));
        submittedCase(oldest, uid, "Adult", "Received", "KBDP-8", Instant.parse("2026-11-30T09:00:00Z"));

        assertThat(ids(list(SUBMITTED))).containsExactly(newest.toString(), newDraft.toString(), middle.toString(),
            oldDraft.toString(), oldest.toString());
    }

    // --- title and kind --------------------------------------------------------------------------------------------

    @Test
    @DisplayName("a draft's title and kind come from its answers; no name is a null title")
    void draftTitleAndKind() throws Exception {
        UUID full = createDraft(named("Adult", " Ann ", "Marie", "Lee"));
        UUID partial = createDraft(minorNamed(null, "  ", "Lee"));
        UUID nothing = createDraft(named("Somebody else", null, null, null));
        UUID none = storedDraft(JSON.createObjectNode());

        String body = list(PATH);

        assertThat(line(body, full)).containsEntry("title", "Ann Marie Lee").containsEntry("kind", "adult");
        assertThat(line(body, partial)).containsEntry("title", "Lee").containsEntry("kind", "minor");
        assertThat(line(body, nothing)).containsEntry("title", null).containsEntry("kind", null);
        assertThat(line(body, none)).containsEntry("title", null).containsEntry("kind", null);
    }

    @Test
    @DisplayName("a minor's draft is titled by the minor's new name, never a stray adult name; an adult's is unchanged")
    void minorDraftTitle() throws Exception {
        UUID minor = createDraft(minorNamed("Robin", null, "Ash"));
        ObjectNode strayAnswers = minorNamed("Sam", "Kit", "Fern");
        withName(strayAnswers, "ajnewname_text_", "Ann", null, "Lee");
        UUID stray = createDraft(strayAnswers);
        ObjectNode adultAnswers = named("Adult", "Ann", null, "Lee");
        withName(adultAnswers, "minorsnewname_text_", "Robin", null, "Ash");
        UUID adult = createDraft(adultAnswers);

        String body = list(PATH);

        assertThat(line(body, minor)).containsEntry("title", "Robin Ash").containsEntry("kind", "minor");
        assertThat(line(body, stray)).containsEntry("title", "Sam Kit Fern").containsEntry("kind", "minor");
        assertThat(line(body, adult)).containsEntry("title", "Ann Lee").containsEntry("kind", "adult");
    }

    @Test
    @DisplayName("a submitted minor's case reads kind minor and its title from the case")
    void minorCase() throws Exception {
        UUID draft = UUID.randomUUID();
        submittedCase(draft, uid, "MinorTransgender", "Received", "KBDP-9", Instant.now());

        assertThat(line(list(SUBMITTED), draft)).containsEntry("kind", "minor").containsEntry("title", "Robin Ash");
    }

    /**
     * A draft written straight to the table, for a test that needs more of one citizen's drafts on the list than the
     * three a citizen may create (plan 20261214-citizen-5a, decision 4).
     */
    private UUID storedDraft(ObjectNode answers) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO deedpoll_citizen_application (id, owner_uid, answers, created_at, updated_at, expires_at)
            VALUES (?, ?, ?::jsonb, now(), now(), now() + interval '30 days')""", id, uid, answers.toString());
        return id;
    }

    // --- deletable and paid ----------------------------------------------------------------------------------------

    @Test
    @DisplayName("deletable and paid come from the stored payment statuses alone")
    void deletableAndPaidFromStoredStatuses() throws Exception {
        final UUID noPayment = createDraft(JSON.createObjectNode());
        UUID endedUnpaid = createDraft(JSON.createObjectNode());
        UUID started = createDraft(JSON.createObjectNode());
        final UUID paid = storedDraft(JSON.createObjectNode());
        final UUID claiming = storedDraft(JSON.createObjectNode());
        payment(endedUnpaid, "failed", Instant.now().minusSeconds(60));
        payment(endedUnpaid, "not_created", Instant.now());
        payment(started, "started", Instant.now());
        payment(paid, "failed", Instant.now().minusSeconds(60));
        payment(paid, "success", Instant.now());
        payment(claiming, "creating", Instant.now());

        String body = list(PATH);

        assertThat(line(body, noPayment)).containsEntry("deletable", true).containsEntry("paid", false);
        assertThat(line(body, endedUnpaid)).containsEntry("deletable", true).containsEntry("paid", false);
        assertThat(line(body, started)).containsEntry("deletable", false).containsEntry("paid", false);
        assertThat(line(body, paid)).containsEntry("deletable", false).containsEntry("paid", true);
        assertThat(line(body, claiming)).containsEntry("deletable", false).containsEntry("paid", false);
    }

    // --- how long the next step usually takes (plan 20261214-citizen-4a) -------------------------------------------

    private void stepDates(String caseId, LocalDate received, LocalDate signatureReceived) {
        jdbc.update("UPDATE deedpoll_deedpoll SET \"dateReceived\" = ?, \"signaturerecieveddate\" = ? "
                + "WHERE id = ?",
            received == null ? null : Timestamp.valueOf(received.atTime(15, 30)),
            signatureReceived == null ? null : Timestamp.valueOf(signatureReceived.atTime(9, 0)), caseId);
    }

    private void figures(double received, double enrolment) {
        doReturn(TODAY).when(timings).today();
        doReturn(Optional.of(received)).when(timings).medianDays(StageInterval.RECEIVED_TO_READY_FOR_MASTER);
        doReturn(Optional.of(enrolment)).when(timings).medianDays(StageInterval.SIGNATURE_RECEIVED_TO_ENROLED);
    }

    @Test
    @DisplayName("a received and a being-enrolled application carry next_step, its usual days rounded up")
    void nextStepOnTheWire() throws Exception {
        figures(4.5, 0.0);
        UUID received = UUID.randomUUID();
        UUID late = UUID.randomUUID();
        UUID enrolling = UUID.randomUUID();
        stepDates(submittedCase(received, uid, "Adult", "Received", "KBDP-T1", Instant.now()), TODAY.minusDays(5),
            null);
        stepDates(submittedCase(late, uid, "Adult", "Received", "KBDP-T2", Instant.now()), TODAY.minusDays(6), null);
        stepDates(submittedCase(enrolling, uid, "Adult", "AwaitingEnrolment", "KBDP-T3", Instant.now()),
            TODAY.minusDays(40), TODAY.minusDays(1));

        String body = list(SUBMITTED);

        assertThat(line(body, received)).containsEntry("next_step",
            Map.of("usual_days", 5, "longer_than_usual", false));
        assertThat(line(body, late)).containsEntry("next_step", Map.of("usual_days", 5, "longer_than_usual", true));
        assertThat(line(body, enrolling)).containsEntry("next_step",
            Map.of("usual_days", 1, "longer_than_usual", false));
    }

    @Test
    @DisplayName("next_step is null for a draft, another step, a null start date and no figure")
    void nextStepNull() throws Exception {
        figures(4.5, 3.0);
        final UUID draft = createDraft(JSON.createObjectNode());
        UUID ready = UUID.randomUUID();
        UUID signing = UUID.randomUUID();
        UUID undated = UUID.randomUUID();
        stepDates(submittedCase(ready, uid, "Adult", "ReadyForMaster", "KBDP-N1", Instant.now()), TODAY, null);
        stepDates(submittedCase(signing, uid, "Adult", "AwaitingSignature", "KBDP-N2", Instant.now()), TODAY, null);
        submittedCase(undated, uid, "Adult", "Received", "KBDP-N3", Instant.now());

        String body = list(SUBMITTED);
        assertThat(line(body, draft)).containsEntry("next_step", null);
        assertThat(line(body, ready)).containsEntry("next_step", null);
        assertThat(line(body, signing)).containsEntry("next_step", null);
        assertThat(line(body, undated)).containsEntry("next_step", null);
        assertThat(line(list(PATH), draft)).containsEntry("next_step", null);

        doReturn(Optional.empty()).when(timings).medianDays(StageInterval.RECEIVED_TO_READY_FOR_MASTER);
        UUID noFigure = UUID.randomUUID();
        stepDates(submittedCase(noFigure, uid, "Adult", "Received", "KBDP-N4", Instant.now()), TODAY, null);
        assertThat(line(list(SUBMITTED), noFigure)).containsEntry("next_step", null);
    }

    @Test
    @DisplayName("the figures are asked for after the list's snapshot has ended, never inside a transaction")
    void figuresOutsideTheSnapshot() throws Exception {
        List<Boolean> inTransaction = new ArrayList<>();
        doReturn(TODAY).when(timings).today();
        doAnswer(invocation -> {
            inTransaction.add(TransactionSynchronizationManager.isActualTransactionActive());
            return Optional.of(4.5);
        }).when(timings).medianDays(StageInterval.RECEIVED_TO_READY_FOR_MASTER);
        UUID received = UUID.randomUUID();
        stepDates(submittedCase(received, uid, "Adult", "Received", "KBDP-X1", Instant.now()), TODAY, null);

        assertThat(line(list(SUBMITTED), received)).containsEntry("next_step",
            Map.of("usual_days", 5, "longer_than_usual", false));
        assertThat(inTransaction).isNotEmpty().containsOnly(false);
    }

    @Test
    @DisplayName("next_step has exactly its two properties: no count, percentile or date")
    void nextStepHasNoCount() throws Exception {
        figures(4.5, 3.0);
        UUID received = UUID.randomUUID();
        stepDates(submittedCase(received, uid, "Adult", "Received", "KBDP-C1", Instant.now()), TODAY, null);

        String body = list(SUBMITTED);

        @SuppressWarnings("unchecked")
        Map<String, Object> step = (Map<String, Object>) line(body, received).get("next_step");
        assertThat(step.keySet()).containsExactlyInAnyOrder("usual_days", "longer_than_usual");
        assertThat(step).containsEntry("usual_days", 5);
        assertThat(body).doesNotContain("count", "median", "percentile", "interval");
    }

    // --- nothing internal reaches the citizen ----------------------------------------------------------------------

    @Test
    @DisplayName("a case with every internal field set shows none of them, and no unexpected property")
    void nothingInternal() throws Exception {
        UUID draft = createDraft(completeAnswers());
        final String reference = submitThroughTheService(draft);
        String caseId = caseId();
        jdbc.update("""
            UPDATE deedpoll_deedpoll SET "feeReference" = 'FEE-SECRET-1', "ccdCaseReference" = '9988776655443322',
                   "dateNoticeSentToLondonGazette" = now(), "publishToLondonGazette" = false,
                   "gazetteCustomised" = true, "gazetteDetails" = '{1,2}'
             WHERE id = ?
            """, caseId);
        jdbc.update("INSERT INTO deedpoll_notes (id, \"deedPollId\", note, \"modifiedOn\") "
            + "VALUES (?, ?, 'NOTE-SECRET-1', now())", UUID.randomUUID().toString(), caseId);
        jdbc.update("""
            INSERT INTO deedpoll_referral (id, "deedPollId", state, decision, "decisionDate", "decidedBy",
                "directionsText", "modifiedOn")
            VALUES (?, ?, 'Decided', 'Approved', now(), 'Master SECRET-NAME', 'DIRECTION-SECRET-1', now())
            """, UUID.randomUUID(), caseId);

        String body = list(SUBMITTED);

        assertThat(lines(body)).hasSize(1);
        assertThat(line(body, draft).keySet()).containsExactlyInAnyOrderElementsOf(LINE_KEYS);
        assertThat(line(body, draft)).containsEntry("reference", reference);
        String paymentReference = jdbc.queryForObject("SELECT payment_reference FROM deedpoll_citizen_submission",
            String.class);
        assertThat(body).doesNotContain(caseId, "FEE-SECRET-1", "9988776655443322", "NOTE-SECRET-1",
            "SECRET-NAME", "DIRECTION-SECRET-1", paymentReference, uid, "a.okonkwo@example.com", "Smith",
            "Approved", "Received\"");
    }
}
