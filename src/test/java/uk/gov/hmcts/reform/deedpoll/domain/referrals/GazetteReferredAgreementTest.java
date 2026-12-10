package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.ReferralState;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Gazette's "referred" query orders directed referrals as {@link PublicationDirection} does: the same fixtures,
 * with the Master's answer standing for Approved, give the same latest referral and so the same result.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class GazetteReferredAgreementTest extends AbstractPostgresContainerTest {
    private static final LocalDateTime BASE = LocalDateTime.of(2026, 3, 1, 9, 0);

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private GazetteRequestRepository requests;
    @Autowired
    private DeedPollRepository cases;

    @Test
    void theQueryAndThePublicationRuleChooseTheSameLatestReferral() {
        Random random = new Random(1205);
        List<String> ids = new ArrayList<>();
        try {
            int agreed = 0;
            for (int i = 0; i < 150; i++) {
                String caseId = UUID.randomUUID().toString();
                ids.add(caseId);
                jdbc.update("INSERT INTO deedpoll_deedpoll (id, \"modifiedOn\") VALUES (?, now())", caseId);
                List<PublicationDirection.Referral> seeded = new ArrayList<>();
                for (int j = 0, count = 1 + random.nextInt(4); j < count; j++) {
                    seeded.add(seed(caseId, random));
                }
                boolean directed = seeded.stream().anyMatch(r ->
                    r.state() == ReferralState.Decided || r.state() == ReferralState.Closed);
                if (!directed) {
                    continue;
                }
                DeedPoll row = cases.findById(caseId).orElseThrow();
                assertThat(requests.referred(List.of(row)).contains(caseId)).as(caseId)
                    .isEqualTo(PublicationDirection.of(seeded));
                agreed++;
            }
            assertThat(agreed).isGreaterThan(50);
        } finally {
            ids.forEach(id -> jdbc.update("DELETE FROM deedpoll_deedpoll WHERE id = ?", id));
        }
    }

    private PublicationDirection.Referral seed(String caseId, Random random) {
        ReferralState state = ReferralState.values()[random.nextInt(ReferralState.values().length)];
        boolean directed = state == ReferralState.Decided || state == ReferralState.Closed;
        // Few distinct days so ties happen, ids that differ in their top bit, and some directed ones undated.
        LocalDateTime date = directed && random.nextInt(8) > 0 ? BASE.plusDays(random.nextInt(3)) : null;
        boolean approved = random.nextBoolean();
        UUID id = new UUID(random.nextLong(), random.nextLong());
        jdbc.update("""
            INSERT INTO deedpoll_referral (id, "deedPollId", state, decision, "decisionDate", "modifiedOn")
            VALUES (?, ?, ?::"ReferralState", ?::"MasterDecision", ?, now())
            """, id, caseId, state.name(), directed ? (approved ? "Approved" : "Rejected") : null,
            date == null ? null : Timestamp.valueOf(date));
        return new PublicationDirection.Referral(id, state, date, directed ? approved : null);
    }
}
