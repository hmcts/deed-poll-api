package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import java.time.Instant;
import java.util.UUID;

/**
 * One line of a citizen's dashboard (plan 20261214, decision 1), built by {@link CitizenApplications} only. It holds
 * nothing internal to the court: no case id, no CCD reference, no payment id or reference, no staff data.
 *
 * @param id          the draft id, for a draft and a submitted application alike
 * @param kind        {@link CitizenApplications#ADULT}, {@link CitizenApplications#MINOR} or null
 * @param title       the new name, or null when no part of it is known
 * @param startedAt   the draft's creation; null for a submitted application whose draft has expired
 * @param updatedAt   drafts only
 * @param expiresAt   drafts only
 * @param submittedAt submitted applications only
 * @param reference   the case's display reference, submitted applications only
 * @param deletable   a draft that holds no money on its stored statuses; false when submitted
 * @param paid        a draft whose latest payment's stored status is success; false when submitted
 * @param nextStep    how long the step being waited for usually takes ({@link CitizenNextSteps}); null for a draft
 *                    and wherever the rule or the figures give nothing
 */
public record CitizenApplicationView(UUID id, String kind, String title, CitizenApplicationStatus status,
                                     CitizenApplicationAction action, Instant startedAt, Instant updatedAt,
                                     Instant expiresAt, Instant submittedAt, String reference, boolean deletable,
                                     boolean paid, CitizenNextStep nextStep) {

    @Override
    public String toString() {
        return "CitizenApplicationView[id=" + id + ", status=" + status + "]";
    }
}
