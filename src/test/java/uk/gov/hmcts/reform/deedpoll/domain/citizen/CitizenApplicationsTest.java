package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollState;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Summary;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository.Listed;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The dashboard's title, kind, action and ordering rules (plan 20261214, decisions 1, 3 and 6). */
class CitizenApplicationsTest {

    private static final Instant T = Instant.parse("2026-12-14T09:00:00Z");

    @Test
    @DisplayName("a title joins the present name parts with single spaces, skipping blanks; none is null")
    void title() {
        assertThat(CitizenApplications.title("Ann", "Marie", "Lee")).isEqualTo("Ann Marie Lee");
        assertThat(CitizenApplications.title(" Ann ", "  ", "Lee")).isEqualTo("Ann Lee");
        assertThat(CitizenApplications.title(null, null, "Lee")).isEqualTo("Lee");
        assertThat(CitizenApplications.title(null, " ", "")).isNull();
    }

    @Test
    @DisplayName("a draft's kind is adult or minor from the journey, anything else null")
    void draftKind() {
        assertThat(CitizenApplications.draftKind("Adult")).isEqualTo("adult");
        assertThat(CitizenApplications.draftKind("Minor")).isEqualTo("minor");
        assertThat(CitizenApplications.draftKind("adult")).isNull();
        assertThat(CitizenApplications.draftKind(null)).isNull();
    }

    @Test
    @DisplayName("a case's kind is minor for every minor type, unknown for Unknown and adult for every other")
    void caseKind() {
        for (DeedPollType type : DeedPollType.values()) {
            String expected = type == DeedPollType.Unknown ? null : type.name().startsWith("Minor") ? "minor" : "adult";
            assertThat(CitizenApplications.caseKind(type)).as(type.name()).isEqualTo(expected);
        }
        assertThat(CitizenApplications.caseKind(null)).isNull();
    }

    @Test
    @DisplayName("a draft continues and a submitted application offers nothing; neither shows the other's dates")
    void actionsAndDates() {
        UUID draftId = UUID.randomUUID();
        CitizenApplicationView draft = CitizenApplications.draft(
            new Summary(draftId, T, T, T.plusSeconds(60), "Adult", "Ann", null, "Lee", true, false));
        assertThat(draft.action()).isEqualTo(CitizenApplicationAction.CONTINUE);
        assertThat(draft.status()).isEqualTo(CitizenApplicationStatus.IN_PROGRESS);
        assertThat(draft.submittedAt()).isNull();
        assertThat(draft.reference()).isNull();

        CitizenApplicationView submitted = CitizenApplications.submitted(new Listed(UUID.randomUUID(), "KBDP-1", T,
            null, DeedPollState.Enroled, null, DeedPollType.Adult, "Ann", null, "Lee"));
        assertThat(submitted.action()).isEqualTo(CitizenApplicationAction.NONE);
        assertThat(submitted.status()).isEqualTo(CitizenApplicationStatus.ENROLLED);
        assertThat(submitted.updatedAt()).isNull();
        assertThat(submitted.expiresAt()).isNull();
        assertThat(submitted.deletable()).isFalse();
        assertThat(submitted.paid()).isFalse();
    }

    @Test
    @DisplayName("merge orders newest first by updated_at or submitted_at, then by id")
    void merge() {
        UUID a = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        UUID b = UUID.fromString("00000000-0000-0000-0000-00000000000b");
        UUID c = UUID.fromString("ffffffff-0000-0000-0000-00000000000c");
        List<CitizenApplicationView> merged = CitizenApplications.merge(
            List.of(new Summary(b, T, T, T, null, null, null, null, true, false)),
            List.of(new Listed(c, "R1", T, null, DeedPollState.Received, null, null, null, null, null),
                new Listed(a, "R2", T.minusSeconds(1), null, DeedPollState.Received, null, null, null, null, null)));
        assertThat(merged).extracting(CitizenApplicationView::id).containsExactly(b, c, a);
    }
}
