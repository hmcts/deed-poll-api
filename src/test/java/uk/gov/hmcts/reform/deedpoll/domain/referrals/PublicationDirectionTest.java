package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import uk.gov.hmcts.reform.deedpoll.domain.referrals.PublicationDirection.Referral;
import uk.gov.hmcts.reform.deedpoll.entity.enums.ReferralState;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The publication-direction rule, with no database. */
class PublicationDirectionTest {

    private static final LocalDateTime DAY1 = LocalDateTime.of(2026, 11, 1, 10, 0);
    private static final LocalDateTime DAY2 = DAY1.plusDays(1);
    private static final LocalDateTime DAY3 = DAY1.plusDays(2);

    private static Referral referral(ReferralState state, LocalDateTime decided, Boolean changes) {
        return new Referral(UUID.randomUUID(), state, decided, changes);
    }

    @Test
    @DisplayName("a case with no referrals is not flagged")
    void noReferrals() {
        assertThat(PublicationDirection.of(List.of())).isFalse();
    }

    @ParameterizedTest
    @EnumSource(ReferralState.class)
    @DisplayName("only a Decided or Closed referral can flag the case, whatever else it holds")
    void onlyDirectedStatesCount(ReferralState state) {
        boolean directed = state == ReferralState.Decided || state == ReferralState.Closed;
        assertThat(PublicationDirection.of(List.of(referral(state, DAY1, true)))).isEqualTo(directed);
    }

    @Test
    @DisplayName("an answer of No or of null is not flagged")
    void noAndUnansweredAreFalse() {
        assertThat(PublicationDirection.of(List.of(referral(ReferralState.Decided, DAY1, false)))).isFalse();
        assertThat(PublicationDirection.of(List.of(referral(ReferralState.Decided, DAY1, null)))).isFalse();
    }

    @Test
    @DisplayName("a closed referral's direction still applies")
    void closedStillFlags() {
        assertThat(PublicationDirection.of(List.of(referral(ReferralState.Closed, DAY1, true)))).isTrue();
    }

    @Test
    @DisplayName("the latest directed referral decides, whatever order they arrive in")
    void latestDecides() {
        Referral yes = referral(ReferralState.Closed, DAY1, true);
        Referral no = referral(ReferralState.Decided, DAY2, false);
        assertThat(PublicationDirection.of(List.of(yes, no))).isFalse();
        assertThat(PublicationDirection.of(List.of(no, yes))).isFalse();

        Referral laterYes = referral(ReferralState.Decided, DAY3, true);
        assertThat(PublicationDirection.of(List.of(laterYes, no, yes))).isTrue();
    }

    @Test
    @DisplayName("a Rejected latest after an earlier Yes gives false: the latest decides")
    void rejectedLatestAfterYes() {
        Referral approvedYes = referral(ReferralState.Closed, DAY1, true);
        Referral rejected = referral(ReferralState.Decided, DAY2, null);
        assertThat(PublicationDirection.of(List.of(approvedYes, rejected))).isFalse();
    }

    @Test
    @DisplayName("a withdrawn referral or a withdrawn direction never counts, even when later")
    void withdrawnNeverCounts() {
        Referral yes = referral(ReferralState.Closed, DAY1, true);
        Referral withdrawn = referral(ReferralState.Withdrawn, DAY3, false);
        Referral claimed = referral(ReferralState.Claimed, null, null);
        assertThat(PublicationDirection.of(List.of(yes, withdrawn, claimed))).isTrue();
    }

    @Test
    @DisplayName("a revised direction is read as it now stands")
    void revisedDirection() {
        UUID id = UUID.randomUUID();
        assertThat(PublicationDirection.of(List.of(new Referral(id, ReferralState.Decided, DAY1, true)))).isTrue();
        assertThat(PublicationDirection.of(List.of(new Referral(id, ReferralState.Decided, DAY2, null)))).isFalse();
    }

    @Test
    @DisplayName("a tie on decision date is broken by the greater id, whatever the order")
    void tiesBrokenById() {
        UUID low = new UUID(0, 1);
        UUID high = new UUID(0, 2);
        Referral lowYes = new Referral(low, ReferralState.Closed, DAY1, true);
        Referral highNo = new Referral(high, ReferralState.Decided, DAY1, false);
        assertThat(PublicationDirection.of(List.of(lowYes, highNo))).isFalse();
        assertThat(PublicationDirection.of(List.of(highNo, lowYes))).isFalse();
        Referral highYes = new Referral(high, ReferralState.Decided, DAY1, true);
        Referral lowNo = new Referral(low, ReferralState.Closed, DAY1, false);
        assertThat(PublicationDirection.of(List.of(highYes, lowNo))).isTrue();
    }

    @Test
    @DisplayName("a directed referral with no date is older than a dated one")
    void undatedIsOldest() {
        Referral undatedYes = referral(ReferralState.Closed, null, true);
        Referral datedNo = referral(ReferralState.Closed, DAY1, false);
        assertThat(PublicationDirection.of(List.of(undatedYes, datedNo))).isFalse();
    }
}
