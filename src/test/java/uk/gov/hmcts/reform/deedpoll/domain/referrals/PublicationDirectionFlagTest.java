package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.Referral;
import uk.gov.hmcts.reform.deedpoll.entity.enums.ReferralState;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollNoteRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.ReferralRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The case's {@code publicationChangesDirected} read-model follows every referral write, through the full context
 * and a real database: it is recomputed from the referral table, never pushed.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PublicationDirectionFlagTest extends AbstractPostgresContainerTest {

    private static final CurrentUser ADA =
        CurrentUser.currentUser(List.of(), "Ada Caseworker", "caseworker-1");

    private static final CurrentUser MARION =
        CurrentUser.currentUser(List.of(Role.JUDICIAL), "Marion Master", "judge-1");

    @Autowired
    private ReferralService service;

    @Autowired
    private DeedPollRepository deedPolls;

    @Autowired
    private ReferralRepository referrals;

    @Autowired
    private DeedPollNoteRepository notes;

    @BeforeEach
    @AfterEach
    void clearTables() {
        notes.deleteAll();
        referrals.deleteAll();
        deedPolls.deleteAll();
    }

    @Test
    @DisplayName("the flag follows decide, revise, withdraw, close and a later referral")
    void followsEveryTransition() {
        DeedPoll deedPoll = new DeedPoll();
        deedPoll.setDateReceived(LocalDateTime.of(2026, 1, 2, 10, 0));
        String caseId = deedPolls.save(deedPoll).getId();
        assertThat(flag(caseId)).isFalse();

        String first = claimed(caseId);
        service.decide(caseId, first, direction("Approved", true), MARION);
        assertThat(flag(caseId)).as("approved with Yes").isTrue();

        service.reviseDirection(caseId, first, ReferralSchemas.parseDirection(Map.of("decision", "Rejected")), MARION);
        assertThat(flag(caseId)).as("revised to Rejected").isFalse();

        service.reviseDirection(caseId, first, direction("Approved", true), MARION);
        assertThat(flag(caseId)).as("revised back to Yes").isTrue();

        service.withdrawDirection(caseId, first, MARION);
        assertThat(flag(caseId)).as("direction withdrawn").isFalse();

        service.decide(caseId, first, direction("Approved", true), MARION);
        service.close(caseId, first, ADA);
        assertThat(flag(caseId)).as("a closed referral's direction still applies").isTrue();

        String second = claimed(caseId);
        service.decide(caseId, second, direction("Approved", false), MARION);
        assertThat(flag(caseId)).as("a later referral directed with No").isFalse();
    }

    private boolean flag(String caseId) {
        return deedPolls.findById(caseId).orElseThrow().isPublicationChangesDirected();
    }

    private static DirectionInput direction(String decision, boolean changes) {
        return ReferralSchemas.parseDirection(Map.of(
            "decision", decision,
            "directionsText", "As directed.",
            "changesToStandardPublication", changes));
    }

    private String claimed(String deedPollId) {
        LocalDateTime picked = LocalDateTime.of(2026, 5, 1, 9, 0);
        Referral referral = new Referral();
        referral.setDeedPoll(deedPolls.findById(deedPollId).orElseThrow());
        referral.setState(ReferralState.Claimed);
        referral.setClaimedById(MARION.userId());
        referral.setClaimedBy(MARION.name());
        referral.setClaimedAt(picked);
        referral.setLastTouchedAt(picked);
        return referrals.save(referral).getId().toString();
    }
}
