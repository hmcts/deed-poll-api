package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import uk.gov.hmcts.reform.deedpoll.entity.enums.ReferralState;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Comparator;
import java.util.UUID;

/**
 * The rule behind the case's publication-direction flag: whether the Master who most recently directed this
 * case asked for changes to the standard Gazette publication.
 *
 * <p>The answer is {@code true} exactly when the case's <em>latest directed live referral</em> has
 * {@code changesToStandardPublication == true}, and {@code false} otherwise. That covers a case with no
 * directed referral, an answer of No, and an answer of null (unanswered, or a rejection, which takes no
 * answer: api#290). "Directed" means {@code Decided} or {@code Closed}, because a closed referral's direction
 * still applies. "Latest" is the greatest {@code decisionDate}, ties broken by the greatest referral id so the
 * answer is deterministic; a directed referral with no decision date is older than any dated one. A
 * {@code Withdrawn} referral, and a direction the Master withdrew (back to {@code Claimed}, direction columns
 * cleared), are not directed and so never count. Previous-system referral fields carry no publication answer
 * and are not considered.
 *
 * <p><strong>This is the rule admin's {@code buildDirectionNotice} applies to live referrals</strong>
 * ({@code deed-poll-admin: libs/deed-poll/src/referrals/direction-notice.ts}); change them together.
 *
 * <p>Like {@link CurrentReferralState}, it holds no database: the column it feeds is a read-model recomputed
 * from truth after every referral write, never pushed from what a caller just did.
 */
final class PublicationDirection {

    private static final Comparator<Referral> LATEST = Comparator
        .comparing(Referral::decisionDate, Comparator.nullsFirst(Comparator.<LocalDateTime>naturalOrder()))
        .thenComparing(Referral::id, Comparator.nullsFirst(PublicationDirection::compareUnsigned));

    private PublicationDirection() {
    }

    /**
     * Orders ids as Postgres orders a {@code uuid} (unsigned, byte by byte), which {@link UUID#compareTo} does
     * not: it compares the two halves as signed longs. V54's backfill picks a tie's winner in SQL, so the two
     * must agree.
     */
    private static int compareUnsigned(UUID a, UUID b) {
        int high = Long.compareUnsigned(a.getMostSignificantBits(), b.getMostSignificantBits());
        return high != 0 ? high : Long.compareUnsigned(a.getLeastSignificantBits(), b.getLeastSignificantBits());
    }

    /**
     * One referral as the rule sees it.
     *
     * @param id                           the referral's id, the tie-break
     * @param state                        its state
     * @param decisionDate                 when it was directed, null if never
     * @param changesToStandardPublication the Master's answer, null when unanswered or a rejection
     */
    record Referral(UUID id, ReferralState state, LocalDateTime decisionDate,
                    Boolean changesToStandardPublication) {
    }

    /**
     * Whether the latest directed live referral asked for changes to the standard publication.
     *
     * @param referrals every referral the case holds, in any order, possibly empty
     * @return true only when the latest directed one answered Yes
     */
    static boolean of(Collection<Referral> referrals) {
        return referrals.stream()
            .filter(r -> r != null && (r.state() == ReferralState.Decided || r.state() == ReferralState.Closed))
            .max(LATEST)
            .map(r -> Boolean.TRUE.equals(r.changesToStandardPublication()))
            .orElse(false);
    }
}
