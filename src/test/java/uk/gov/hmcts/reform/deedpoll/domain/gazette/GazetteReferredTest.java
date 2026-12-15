package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Whether a case is referred, through the real repository: Decision 1 of the four-spreadsheets plan. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "deedpoll.gazette.enabled=true", "notify.api-key=synthetic-not-used",
    "notify.email-reply-to-id=10000000-0000-0000-0000-000000000001", "notify.document-retention-weeks=4",
    "notify.templates.gazette=20000000-0000-0000-0000-000000000001",
    "notify.templates.gazette-mixed=20000000-0000-0000-0000-000000000001"
})
class GazetteReferredTest extends AbstractPostgresContainerTest {
    private static final String SUBJECT = "gazette-referred-test";
    private static final CurrentUser DELIVERY_MANAGER =
        CurrentUser.currentUser(List.of(Role.DELIVERY_MANAGER), "Gazette Delivery Manager", SUBJECT);
    private static final LocalDateTime DAY = LocalDateTime.of(2026, 3, 1, 9, 0);
    /** Ids that order LOW before HIGH (as Postgres orders a uuid) yet stay unique across cases. */
    private static final long LOW = 1;
    private static final long HIGH = 2;
    private static final AtomicLong UNIQUE = new AtomicLong();

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private GazetteRequestRepository requests;
    @Autowired
    private DeedPollRepository cases;
    @Autowired
    private GazettePreviews previews;
    @Autowired
    private GazetteRequestLedger ledger;

    private final List<String> fixtureCases = new ArrayList<>();
    private Map<String, Object> oldSettings;

    @BeforeEach
    void configureRecipient() {
        oldSettings = jdbc.queryForMap("SELECT * FROM deedpoll_gazette_settings WHERE id = 1");
        jdbc.update("""
            UPDATE deedpoll_gazette_settings SET recipient_email = 'gazette@example.com', revision = 1,
                updated_at = now(), updated_by_id = 'fixture', updated_by_name = 'Fixture' WHERE id = 1
            """);
    }

    @AfterEach
    void clean() {
        for (String id : fixtureCases) {
            jdbc.update("DELETE FROM deedpoll_deedpoll WHERE id = ?", id);
        }
        jdbc.update("""
            UPDATE deedpoll_gazette_settings SET recipient_email = ?, revision = ?, updated_at = ?,
                updated_by_id = ?, updated_by_name = ? WHERE id = 1
            """, oldSettings.get("recipient_email"), oldSettings.get("revision"), oldSettings.get("updated_at"),
            oldSettings.get("updated_by_id"), oldSettings.get("updated_by_name"));
    }

    @Test
    void everyRowOfTheDecisionTable() {
        // none / none or Rejected -> no; none / Approved -> yes
        assertThat(referred(null)).isFalse();
        assertThat(referred("Rejected")).isFalse();
        assertThat(referred("Approved")).isTrue();
        // Approved -> yes whatever the legacy answer; Rejected -> no whatever it is
        for (String legacy : new String[] {null, "Approved", "Rejected"}) {
            assertThat(referred(legacy, ref(LOW, "Decided", "Approved", 0))).as("approved, " + legacy).isTrue();
            assertThat(referred(legacy, ref(LOW, "Decided", "Rejected", 0))).as("rejected, " + legacy).isFalse();
            assertThat(referred(legacy, ref(LOW, "Closed", "Approved", 0), ref(HIGH, "Closed", "Rejected", 1)))
                .as("approved then rejected, " + legacy).isFalse();
            assertThat(referred(legacy, ref(LOW, "Closed", "Rejected", 0), ref(HIGH, "Closed", "Approved", 1)))
                .as("rejected then approved, " + legacy).isTrue();
            assertThat(referred(legacy, ref(LOW, "Closed", "Approved", 0), ref(HIGH, "Open", null, -1),
                ref(5, "Withdrawn", null, -1), ref(5, "Claimed", null, -1)))
                .as("approved, then one open, one withdrawn, one claimed, " + legacy).isTrue();
            assertThat(referred(legacy, ref(LOW, "Closed", "Approved", 0), ref(HIGH, "Closed", "Rejected", 0)))
                .as("same date, the greater id decides, " + legacy).isFalse();
            assertThat(referred(legacy, ref(HIGH, "Closed", "Approved", 0), ref(LOW, "Closed", "Rejected", 0)))
                .as("same date, the greater id decides, " + legacy).isTrue();
        }
    }

    @Test
    void undatedDirectionIsOlderThanADatedOne() {
        assertThat(referred(null, ref(HIGH, "Decided", "Approved", -1), ref(LOW, "Decided", "Rejected", 0)))
            .isFalse();
        assertThat(referred(null, ref(LOW, "Decided", "Rejected", -1), ref(HIGH, "Decided", "Approved", 0)))
            .isTrue();
    }

    @Test
    void openClaimedAndWithdrawnAloneAreNotReferred() {
        for (String state : List.of("Open", "Claimed", "Withdrawn")) {
            assertThat(referred(null, ref(LOW, state, null, -1))).as(state).isFalse();
        }
    }

    @Test
    void withdrawnDirectionDoesNotCount() {
        // The judge withdrew: back to Claimed with the direction columns cleared.
        String id = fixture("Adult", null);
        referral(id, ref(LOW, "Claimed", null, -1));
        assertThat(requests.referred(List.of(record(id)))).isEmpty();
        String earlier = fixture("Adult", null);
        referral(earlier, ref(LOW, "Closed", "Approved", 0));
        referral(earlier, ref(HIGH, "Claimed", null, -1));
        assertThat(requests.referred(List.of(record(earlier)))).containsExactly(earlier);
    }

    @Test
    void migratedCaseFollowsItsOwnMasterDecision() {
        // V7 left the referral Closed with no decision.
        for (String legacy : new String[] {"Approved", "Rejected", null}) {
            assertThat(referred(legacy, ref(LOW, "Closed", null, 0))).as(String.valueOf(legacy))
                .isEqualTo("Approved".equals(legacy));
        }
    }

    @Test
    void previewCountsStayTotalsAcrossTheReferredAndNotReferredGroups() {
        String adultReferred = fixture("Adult", null);
        referral(adultReferred, ref(LOW, "Closed", "Approved", 0));
        String adultPlain = fixture("Adult", null);
        String minorReferred = fixture("Minor", null);
        referral(minorReferred, ref(LOW, "Closed", "Approved", 0));
        GazettePreview preview = previews.preview(DELIVERY_MANAGER,
            List.of(adultReferred, adultPlain, minorReferred));
        assertThat(preview.adultCount()).isEqualTo(2);
        assertThat(preview.minorCount()).isEqualTo(1);
        assertThat(preview.caseCount()).isEqualTo(3);
    }

    @Test
    void everyTypeReferredOrNotLandsInItsThreeSheetGroup() {
        Map<String, GazetteGroup[]> expected = Map.of(
            "Adult", new GazetteGroup[] {GazetteGroup.ADULT_REFERRED, GazetteGroup.ADULT_NOT_REFERRED},
            "AdultTransgender", new GazetteGroup[] {GazetteGroup.ADULT_REFERRED, GazetteGroup.ADULT_NOT_REFERRED},
            "Minor", new GazetteGroup[] {GazetteGroup.MINORS, GazetteGroup.MINORS},
            "MinorTransgender", new GazetteGroup[] {GazetteGroup.MINORS, GazetteGroup.MINORS});
        for (Map.Entry<String, GazetteGroup[]> type : expected.entrySet()) {
            String referredCase = fixture(type.getKey(), null);
            referral(referredCase, ref(LOW, "Closed", "Approved", 0));
            String plainCase = fixture(type.getKey(), null);
            List<DeedPoll> rows = List.of(record(referredCase), record(plainCase));
            Set<String> referred = requests.referred(rows);
            assertThat(referred).containsExactly(referredCase);
            assertThat(rows.stream().map(row -> GazetteInput.from(row, referred.contains(row.getId())).group()))
                .as(type.getKey()).containsExactly(type.getValue());
        }
    }

    @Test
    void dateReferredAloneIsNotReferred() {
        String id = fixture("Adult", null);
        jdbc.update("UPDATE deedpoll_deedpoll SET \"dateReferred\" = '2026-01-01' WHERE id = ?", id);
        assertThat(requests.referred(List.of(record(id)))).isEmpty();
    }

    @Test
    void recordingRevisingAndWithdrawingADirectionAreEachSelectionChanged() {
        String id = fixture("Adult", null);
        UUID referral = rank(LOW);
        jdbc.update("""
            INSERT INTO deedpoll_referral (id, "deedPollId", state, "modifiedOn") VALUES (?, ?, 'Claimed', now())
            """, referral, id);
        // record
        GazettePreview recorded = previews.preview(DELIVERY_MANAGER, List.of(id));
        jdbc.update("UPDATE deedpoll_referral SET state = 'Decided', decision = 'Approved', \"decisionDate\" = ? "
            + "WHERE id = ?", Timestamp.valueOf(DAY), referral);
        assertSelectionChanged(id, recorded);
        // revise
        GazettePreview revised = previews.preview(DELIVERY_MANAGER, List.of(id));
        jdbc.update("UPDATE deedpoll_referral SET decision = 'Rejected' WHERE id = ?", referral);
        assertSelectionChanged(id, revised);
        // withdraw
        jdbc.update("UPDATE deedpoll_referral SET decision = 'Approved' WHERE id = ?", referral);
        GazettePreview withdrawn = previews.preview(DELIVERY_MANAGER, List.of(id));
        jdbc.update("UPDATE deedpoll_referral SET state = 'Claimed', decision = NULL, \"decisionDate\" = NULL "
            + "WHERE id = ?", referral);
        assertSelectionChanged(id, withdrawn);
    }

    @Test
    void everySelectedCaseLandsInExactlyOneCorrectGroup() {
        Random random = new Random(20261205);
        String[] types = {"Adult", "AdultTransgender", "Minor", "MinorTransgender"};
        List<DeedPoll> rows = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            String legacy = new String[] {null, "Approved", "Rejected"}[random.nextInt(3)];
            String id = fixture(types[random.nextInt(types.length)], legacy);
            int count = random.nextInt(3);
            for (int j = 0; j < count; j++) {
                String state = new String[] {"Open", "Claimed", "Decided", "Closed", "Withdrawn"}[random.nextInt(5)];
                String decision = new String[] {"Approved", "Rejected", null}[random.nextInt(3)];
                referral(id, new R(new UUID(random.nextLong(), random.nextLong()), state, decision,
                    random.nextInt(3)));
            }
            rows.add(record(id));
        }
        Set<String> referred = requests.referred(rows);
        List<GazetteInput> inputs = rows.stream()
            .map(row -> GazetteInput.from(row, referred.contains(row.getId()))).toList();
        Map<GazetteGroup, List<GazetteInput>> byGroup = inputs.stream()
            .collect(Collectors.groupingBy(GazetteInput::group));
        assertThat(byGroup.values().stream().mapToInt(List::size).sum()).isEqualTo(rows.size());
        // A new batch is the three-sheet layout: a minor's referral answer never chooses its sheet.
        assertThat(byGroup.keySet()).containsExactlyInAnyOrderElementsOf(GazetteLayout.THREE_SHEETS.groups());
        assertThat(inputs.stream().filter(input -> input.kind().equals("minor") && referred.contains(input.caseId())))
            .isNotEmpty();
        for (GazetteInput input : inputs) {
            assertThat(input.group().adultLayout()).isEqualTo(input.kind().equals("adult"));
            if (input.kind().equals("adult")) {
                assertThat(input.group()).isEqualTo(referred.contains(input.caseId())
                    ? GazetteGroup.ADULT_REFERRED : GazetteGroup.ADULT_NOT_REFERRED);
            } else {
                assertThat(input.group()).isEqualTo(GazetteGroup.MINORS);
            }
        }
        long adults = inputs.stream().filter(input -> input.kind().equals("adult")).count();
        assertThat(byGroup.entrySet().stream().filter(e -> e.getKey().adultLayout())
            .mapToInt(e -> e.getValue().size()).sum()).isEqualTo((int) adults);
    }

    private void assertSelectionChanged(String id, GazettePreview preview) {
        assertThatThrownBy(() -> ledger.admit(DELIVERY_MANAGER, UUID.randomUUID(), List.of(id),
            preview.selectionFingerprint(), preview.recipientRevision()))
            .isInstanceOfSatisfying(GazetteRefusal.class,
                error -> assertThat(error.code()).isEqualTo(GazetteRefusal.Code.SELECTION_CHANGED));
    }

    /** One referral: day is the offset from the base date, negative for none. */
    private record R(UUID id, String state, String decision, int day) {
    }

    private static R ref(long rank, String state, String decision, int day) {
        return new R(rank(rank), state, decision, day);
    }

    private boolean referred(String legacy, R... referrals) {
        String id = fixture("Adult", legacy);
        for (R referral : referrals) {
            referral(id, referral);
        }
        return requests.referred(List.of(record(id))).contains(id);
    }

    private void referral(String caseId, R r) {
        jdbc.update("""
            INSERT INTO deedpoll_referral (id, "deedPollId", state, decision, "decisionDate", "modifiedOn")
            VALUES (?, ?, ?::"ReferralState", ?::"MasterDecision", ?, now())
            """, r.id(), caseId, r.state(), r.decision(),
            r.day() < 0 ? null : Timestamp.valueOf(DAY.plusDays(r.day())));
    }

    private static UUID rank(long rank) {
        return new UUID(rank, UNIQUE.incrementAndGet());
    }

    private DeedPoll record(String id) {
        return cases.findById(id).orElseThrow();
    }

    private String fixture(String type, String masterDecision) {
        String id = UUID.randomUUID().toString();
        fixtureCases.add(id);
        jdbc.update("""
            INSERT INTO deedpoll_deedpoll (id, "modifiedOn", type, state, "dateEnroled", "displayReference",
                "masterDecision")
            VALUES (?, now(), ?::"DeedPollType", 'Enroled', '2026-01-01', ?, ?::"MasterDecision")
            """, id, type, "reference-" + id, masterDecision);
        return id;
    }
}
