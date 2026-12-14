package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollState;

import java.time.LocalDateTime;

/**
 * The one mapping from a submitted application's case to the status its citizen is shown
 * (plan 20261214, decision 2).
 *
 * <p>Checked first to last: a confirmation wait ({@code awaitingConfirmationSince} set) beats every
 * state, then the stored {@code state} column, which {@code CaseState} derives on every write and
 * which is read here rather than re-derived. There is no date comparison: a further-documents
 * request after Ready for Master still reads {@link CitizenApplicationStatus#RECEIVED}, because the
 * stored state says so. The switch has no {@code default}, so a new {@link DeedPollState} member
 * fails to compile until somebody decides what the citizen sees.
 */
public final class CitizenStatuses {

    private CitizenStatuses() {
    }

    /** The status of an unsubmitted draft. */
    public static CitizenApplicationStatus draft() {
        return CitizenApplicationStatus.IN_PROGRESS;
    }

    /** The status of a submitted application, from its case. */
    public static CitizenApplicationStatus of(DeedPoll deedPoll) {
        return of(deedPoll.getState(), deedPoll.getAwaitingConfirmationSince());
    }

    /**
     * The status of a submitted application, from the two case fields it depends on. A case with no
     * stored state yet (a write always derives one, so this is not expected) reads as received: it
     * has been submitted and nothing has happened to it.
     */
    public static CitizenApplicationStatus of(DeedPollState state, LocalDateTime awaitingConfirmationSince) {
        if (awaitingConfirmationSince != null) {
            return CitizenApplicationStatus.CONFIRMATION_NEEDED;
        }
        if (state == null) {
            return CitizenApplicationStatus.RECEIVED;
        }
        return switch (state) {
            case AwaitingFurtherDocs -> CitizenApplicationStatus.MORE_INFORMATION_NEEDED;
            case Received, ReadyForMaster -> CitizenApplicationStatus.RECEIVED;
            case ReferredToMaster -> CitizenApplicationStatus.BEING_CONSIDERED;
            case AwaitingSignature -> CitizenApplicationStatus.SIGNATURE_NEEDED;
            case AwaitingEnrolment -> CitizenApplicationStatus.BEING_ENROLLED;
            case Enroled -> CitizenApplicationStatus.ENROLLED;
            case Returned -> CitizenApplicationStatus.RETURNED;
        };
    }
}
