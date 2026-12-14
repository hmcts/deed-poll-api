package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.reform.deedpoll.domain.mi.CitizenTimingProperties;
import uk.gov.hmcts.reform.deedpoll.domain.mi.MiStatementTimeout;
import uk.gov.hmcts.reform.deedpoll.domain.mi.StageInterval;
import uk.gov.hmcts.reform.deedpoll.domain.mi.StageTimings;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollState;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository.Listed;
import uk.gov.hmcts.reform.deedpoll.repository.ManagementInformationRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static uk.gov.hmcts.reform.deedpoll.domain.mi.StageInterval.RECEIVED_TO_READY_FOR_MASTER;
import static uk.gov.hmcts.reform.deedpoll.domain.mi.StageInterval.SIGNATURE_RECEIVED_TO_ENROLED;

/** Which citizen step has a usual length, and how it is put (plan 20261214-citizen-4a, decisions 4 and 5). */
class CitizenNextStepsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);

    /**
     * Every stored state, and the interval a {@code RECEIVED} status has in it. A new {@link DeedPollState} fails
     * {@link #everyStateClassified} until it is added here.
     */
    private static final Map<DeedPollState, Optional<StageInterval>> RECEIVED_IN = new EnumMap<>(Map.of(
        DeedPollState.Received, Optional.of(RECEIVED_TO_READY_FOR_MASTER),
        DeedPollState.ReadyForMaster, Optional.empty(),
        DeedPollState.AwaitingFurtherDocs, Optional.empty(),
        DeedPollState.ReferredToMaster, Optional.empty(),
        DeedPollState.AwaitingSignature, Optional.empty(),
        DeedPollState.AwaitingEnrolment, Optional.empty(),
        DeedPollState.Enroled, Optional.empty(),
        DeedPollState.Returned, Optional.empty()));

    private final StageTimings timings = mock(StageTimings.class);

    @Test
    @DisplayName("every stored state is classified")
    void everyStateClassified() {
        assertThat(RECEIVED_IN.keySet()).isEqualTo(EnumSet.allOf(DeedPollState.class));
    }

    @Test
    @DisplayName("only RECEIVED in Received and BEING_ENROLLED have an interval, whatever the state")
    void everyStatusAndState() {
        for (CitizenApplicationStatus status : CitizenApplicationStatus.values()) {
            for (DeedPollState state : DeedPollState.values()) {
                Optional<StageInterval> expected = switch (status) {
                    case RECEIVED -> RECEIVED_IN.get(state);
                    case BEING_ENROLLED -> Optional.of(SIGNATURE_RECEIVED_TO_ENROLED);
                    default -> Optional.empty();
                };
                assertThat(CitizenNextSteps.intervalFor(status, state)).as(status + " in " + state)
                    .isEqualTo(expected);
            }
            assertThat(CitizenNextSteps.intervalFor(status, null)).as(status + " with no state")
                .isEqualTo(status == CitizenApplicationStatus.BEING_ENROLLED
                    ? Optional.of(SIGNATURE_RECEIVED_TO_ENROLED) : Optional.empty());
        }
    }

    @Test
    @DisplayName("a received case's step started on dateReceived, a being-enrolled one's on signaturerecieveddate")
    void startDates() {
        LocalDate received = LocalDate.of(2026, 12, 1);
        LocalDate signature = LocalDate.of(2026, 12, 2);
        Listed listed = listed(DeedPollState.Received, received, signature);
        assertThat(CitizenNextSteps.startedOn(CitizenApplicationStatus.RECEIVED, listed)).isEqualTo(received);
        assertThat(CitizenNextSteps.startedOn(CitizenApplicationStatus.BEING_ENROLLED, listed)).isEqualTo(signature);
    }

    @Test
    @DisplayName("usual days round up and are at least 1: 4.5 shows 5, 4.01 shows 5, 5 shows 5, 0 shows 1")
    void roundsUp() {
        assertThat(CitizenNextSteps.of(4.5, TODAY, TODAY).usualDays()).isEqualTo(5);
        assertThat(CitizenNextSteps.of(4.01, TODAY, TODAY).usualDays()).isEqualTo(5);
        assertThat(CitizenNextSteps.of(5.0, TODAY, TODAY).usualDays()).isEqualTo(5);
        assertThat(CitizenNextSteps.of(0.0, TODAY, TODAY).usualDays()).isEqualTo(1);
        assertThat(CitizenNextSteps.of(0.0, TODAY, TODAY).longerThanUsual()).isFalse();
    }

    @Test
    @DisplayName("longer than usual only once the days since the start exceed the usual days; equal is not")
    void longerThanUsualBoundary() {
        assertThat(CitizenNextSteps.of(5.0, TODAY.minusDays(4), TODAY).longerThanUsual()).isFalse();
        assertThat(CitizenNextSteps.of(5.0, TODAY.minusDays(5), TODAY).longerThanUsual()).isFalse();
        assertThat(CitizenNextSteps.of(5.0, TODAY.minusDays(6), TODAY).longerThanUsual()).isTrue();
        assertThat(CitizenNextSteps.of(4.5, TODAY.minusDays(5), TODAY)).isEqualTo(new CitizenNextStep(5, false));
        assertThat(CitizenNextSteps.of(4.5, TODAY.minusDays(6), TODAY)).isEqualTo(new CitizenNextStep(5, true));
    }

    @Test
    @DisplayName("a received case with a figure shows it, measured from dateReceived to the aggregate's today")
    void receivedWithAFigure() {
        when(timings.medianDays(RECEIVED_TO_READY_FOR_MASTER)).thenReturn(Optional.of(4.5));
        when(timings.today()).thenReturn(TODAY);

        assertThat(CitizenNextSteps.of(CitizenApplicationStatus.RECEIVED,
            listed(DeedPollState.Received, TODAY.minusDays(6), null), timings)).isEqualTo(new CitizenNextStep(5, true));
    }

    @Test
    @DisplayName("a being-enrolled case with a figure shows it, measured from signaturerecieveddate")
    void beingEnrolledWithAFigure() {
        when(timings.medianDays(SIGNATURE_RECEIVED_TO_ENROLED)).thenReturn(Optional.of(10.0));
        when(timings.today()).thenReturn(TODAY);

        assertThat(CitizenNextSteps.of(CitizenApplicationStatus.BEING_ENROLLED,
            listed(DeedPollState.AwaitingEnrolment, TODAY.minusDays(30), TODAY.minusDays(3)), timings))
            .isEqualTo(new CitizenNextStep(10, false));
    }

    @Test
    @DisplayName("a received case already Ready for Master, or any other status, shows nothing and asks nothing")
    void noIntervalNoFigure() {
        assertThat(CitizenNextSteps.of(CitizenApplicationStatus.RECEIVED,
            listed(DeedPollState.ReadyForMaster, TODAY, TODAY), timings)).isNull();
        assertThat(CitizenNextSteps.of(CitizenApplicationStatus.SIGNATURE_NEEDED,
            listed(DeedPollState.AwaitingSignature, TODAY, TODAY), timings)).isNull();
        verifyNoInteractions(timings);
    }

    @Test
    @DisplayName("a null start date shows nothing and asks nothing")
    void nullStartDate() {
        assertThat(CitizenNextSteps.of(CitizenApplicationStatus.RECEIVED,
            listed(DeedPollState.Received, null, TODAY), timings)).isNull();
        assertThat(CitizenNextSteps.of(CitizenApplicationStatus.BEING_ENROLLED,
            listed(DeedPollState.AwaitingEnrolment, TODAY, null), timings)).isNull();
        verifyNoInteractions(timings);
    }

    @Test
    @DisplayName("no figure (below the threshold or a null median) shows nothing")
    void noFigure() {
        when(timings.medianDays(any())).thenReturn(Optional.empty());

        assertThat(CitizenNextSteps.of(CitizenApplicationStatus.RECEIVED,
            listed(DeedPollState.Received, TODAY, null), timings)).isNull();
    }

    @Test
    @DisplayName("an aggregate whose query fails shows nothing and throws nothing")
    void aggregateFailing() {
        ManagementInformationRepository repository = mock(ManagementInformationRepository.class);
        when(repository.stageTimings(any(), any())).thenThrow(new IllegalStateException("database down"));
        StageTimings failing = new StageTimings(repository, mock(MiStatementTimeout.class),
            mock(PlatformTransactionManager.class), new CitizenTimingProperties(1));

        assertThat(CitizenNextSteps.of(CitizenApplicationStatus.RECEIVED,
            listed(DeedPollState.Received, TODAY, null), failing)).isNull();
    }

    static Listed listed(DeedPollState state, LocalDate dateReceived, LocalDate signatureReceived) {
        return new Listed(UUID.randomUUID(), "KBDP-1", Instant.parse("2026-12-01T09:00:00Z"), null, state,
            (LocalDateTime) null, DeedPollType.Adult, "Ann", null, "Lee", dateReceived, signatureReceived);
    }
}
