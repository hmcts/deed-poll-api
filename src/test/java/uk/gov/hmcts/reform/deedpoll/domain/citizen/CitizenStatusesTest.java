package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollState;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class CitizenStatusesTest {

    private static final LocalDateTime WAITING = LocalDateTime.of(2026, 12, 10, 9, 30);

    private static DeedPoll caseIn(DeedPollState state) {
        DeedPoll deedPoll = new DeedPoll();
        deedPoll.setState(state);
        return deedPoll;
    }

    @ParameterizedTest
    @CsvSource({
        "Received, RECEIVED",
        "ReadyForMaster, RECEIVED",
        "ReferredToMaster, BEING_CONSIDERED",
        "Enroled, ENROLLED",
        "Returned, RETURNED",
        "AwaitingFurtherDocs, MORE_INFORMATION_NEEDED",
        "AwaitingSignature, SIGNATURE_NEEDED",
        "AwaitingEnrolment, BEING_ENROLLED"
    })
    void eachStateHasItsCitizenStatus(DeedPollState state, CitizenApplicationStatus expected) {
        assertThat(CitizenStatuses.of(caseIn(state))).isEqualTo(expected);
    }

    @Test
    void theConfirmationWaitBeatsReturned() {
        DeedPoll deedPoll = caseIn(DeedPollState.Returned);
        deedPoll.setAwaitingConfirmationSince(WAITING);

        assertThat(CitizenStatuses.of(deedPoll)).isEqualTo(CitizenApplicationStatus.CONFIRMATION_NEEDED);
    }

    @ParameterizedTest
    @EnumSource(DeedPollState.class)
    void theConfirmationWaitBeatsEveryState(DeedPollState state) {
        assertThat(CitizenStatuses.of(state, WAITING)).isEqualTo(CitizenApplicationStatus.CONFIRMATION_NEEDED);
    }

    @Test
    void awaitingFurtherDocsIsMoreInformationNeeded() {
        DeedPoll deedPoll = caseIn(DeedPollState.AwaitingFurtherDocs);
        deedPoll.setAwaitingFurtherDocsInfo(WAITING);

        assertThat(CitizenStatuses.of(deedPoll)).isEqualTo(CitizenApplicationStatus.MORE_INFORMATION_NEEDED);
    }

    @Test
    void furtherDocumentsRequestAfterReadyForMasterReadsReceived() {
        DeedPoll deedPoll = caseIn(DeedPollState.ReadyForMaster);
        deedPoll.setAwaitingFurtherDocsInfo(WAITING);

        assertThat(CitizenStatuses.of(deedPoll)).isEqualTo(CitizenApplicationStatus.RECEIVED);
    }

    @Test
    void everyStateMapsToASubmittedStatus() {
        for (DeedPollState state : DeedPollState.values()) {
            assertThat(CitizenStatuses.of(state, null))
                .as(state.name())
                .isNotNull()
                .isNotEqualTo(CitizenApplicationStatus.IN_PROGRESS)
                .isNotEqualTo(CitizenApplicationStatus.CONFIRMATION_NEEDED);
        }
    }

    @Test
    void caseWithNoStateYetReadsReceived() {
        assertThat(CitizenStatuses.of(caseIn(null))).isEqualTo(CitizenApplicationStatus.RECEIVED);
    }

    @Test
    void draftIsInProgress() {
        assertThat(CitizenStatuses.draft()).isEqualTo(CitizenApplicationStatus.IN_PROGRESS);
    }
}
