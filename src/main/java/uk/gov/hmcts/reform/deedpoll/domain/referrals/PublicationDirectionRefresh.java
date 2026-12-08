package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.entity.enums.ReferralState;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.ReferralRepository;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Recomputes one case's {@code publicationChangesDirected} from the referral table, by {@link PublicationDirection},
 * and writes it through {@link DeedPollRepository#writePublicationChangesDirected}. It touches only this database,
 * so application deletion's restore can call it: V54's backfill skips a fenced case, and a restore lifts the fence.
 */
@Component
public class PublicationDirectionRefresh {

    private final DeedPollRepository deedPolls;
    private final ReferralRepository referrals;

    public PublicationDirectionRefresh(DeedPollRepository deedPolls, ReferralRepository referrals) {
        this.deedPolls = deedPolls;
        this.referrals = referrals;
    }

    /**
     * Recomputes and writes one case's flag, inside the caller's transaction.
     *
     * @param deedPollId the case, which must not be fenced when this is called
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void refresh(String deedPollId) {
        deedPolls.writePublicationChangesDirected(
            deedPollId,
            PublicationDirection.of(referrals.findPublicationDirectionInputsByDeedPollId(deedPollId).stream()
                .map(row -> new PublicationDirection.Referral(
                    (UUID) row[0], (ReferralState) row[1], (LocalDateTime) row[2], (Boolean) row[3]))
                .toList()));
    }
}
