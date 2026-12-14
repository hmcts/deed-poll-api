package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import uk.gov.hmcts.reform.deedpoll.domain.mi.StageInterval;
import uk.gov.hmcts.reform.deedpoll.domain.mi.StageTimings;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollState;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository.Listed;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * The one statement of which citizen step has a usual length (plan 20261214-citizen-4a, decisions 4 and 5): only where
 * a K2 interval ends where the citizen's step ends.
 *
 * <table>
 *   <caption>The rule</caption>
 *   <tr><th>Status, with the case's stored state</th><th>Interval</th><th>The step started on</th></tr>
 *   <tr><td>{@code RECEIVED} while the state is {@code Received} (not {@code ReadyForMaster})</td>
 *       <td>{@link StageInterval#RECEIVED_TO_READY_FOR_MASTER}</td><td>{@code dateReceived}</td></tr>
 *   <tr><td>{@code BEING_ENROLLED}</td><td>{@link StageInterval#SIGNATURE_RECEIVED_TO_ENROLED}</td>
 *       <td>{@code signaturerecieveddate}</td></tr>
 *   <tr><td>everything else, every draft</td><td>none</td><td>-</td></tr>
 * </table>
 *
 * <p>Both switches are over the status and have no {@code default}, so a new {@link CitizenApplicationStatus} fails to
 * compile until somebody classifies it; {@code CitizenNextStepsTest} walks every {@link DeedPollState}.
 */
public final class CitizenNextSteps {

    private CitizenNextSteps() {
    }

    /** The interval that ends where the citizen's step ends, if there is one. */
    public static Optional<StageInterval> intervalFor(CitizenApplicationStatus status, DeedPollState state) {
        return switch (status) {
            case RECEIVED -> state == DeedPollState.Received
                ? Optional.of(StageInterval.RECEIVED_TO_READY_FOR_MASTER) : Optional.empty();
            case BEING_ENROLLED -> Optional.of(StageInterval.SIGNATURE_RECEIVED_TO_ENROLED);
            case IN_PROGRESS, CONFIRMATION_NEEDED, MORE_INFORMATION_NEEDED, BEING_CONSIDERED, SIGNATURE_NEEDED,
                 ENROLLED, RETURNED -> Optional.empty();
        };
    }

    /**
     * The day the citizen's step started, for a status {@link #intervalFor} gives an interval; otherwise null.
     */
    static LocalDate startedOn(CitizenApplicationStatus status, Listed submitted) {
        return switch (status) {
            case RECEIVED -> submitted.dateReceived();
            case BEING_ENROLLED -> submitted.signatureReceivedDate();
            case IN_PROGRESS, CONFIRMATION_NEEDED, MORE_INFORMATION_NEEDED, BEING_CONSIDERED, SIGNATURE_NEEDED,
                 ENROLLED, RETURNED -> null;
        };
    }

    /**
     * A submitted application's next step, or null when the rule gives no interval, the step's start date is null, or
     * the aggregate has no figure for it (below the threshold, a null median, or a failure). The aggregate is asked
     * only when the first two are known, so a list with no such line never computes it.
     */
    static CitizenNextStep of(CitizenApplicationStatus status, Listed submitted, StageTimings timings) {
        Optional<StageInterval> interval = intervalFor(status, submitted.state());
        if (interval.isEmpty()) {
            return null;
        }
        LocalDate started = startedOn(status, submitted);
        if (started == null) {
            return null;
        }
        return timings.medianDays(interval.get()).map(median -> of(median, started, timings.today())).orElse(null);
    }

    /** The usual days (the median rounded up, at least 1) and whether today is past them. */
    static CitizenNextStep of(double medianDays, LocalDate started, LocalDate today) {
        int usualDays = Math.max(1, (int) Math.ceil(medianDays));
        return new CitizenNextStep(usualDays, ChronoUnit.DAYS.between(started, today) > usualDays);
    }
}
