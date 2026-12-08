package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What {@link GazetteInput#from} writes for a customised case and for a transgender minor.
 */
class GazetteCustomisedSheetTest {
    private static DeedPoll named(DeedPollType type, boolean customised, Integer... details) {
        DeedPoll row = new DeedPoll();
        row.setId("c1");
        row.setType(type);
        row.setNewForename("Alex");
        row.setNewMiddleName("Lee");
        row.setNewSurname("Example");
        row.setOldForename("Sam");
        row.setOldMiddleName("Jo");
        row.setOldSurname("Sample");
        row.setApplicantEmail("a@example.com");
        row.setGazetteCustomised(customised);
        row.setGazetteDetails(details);
        return row;
    }

    private static String cell(GazetteInput input, GazetteColumn column) {
        int index = GazetteColumn.columns(input.kind().equals("adult")).indexOf(column);
        return (String) input.values().get(index);
    }

    @Test
    void anAdultCustomisedCaseShowsOnlyItsTickedDetailsAndKeepsTheLayout() {
        GazetteInput input = GazetteInput.from(named(DeedPollType.Adult, true,
            GazetteColumn.NEW_SURNAME.code(), GazetteColumn.OLD_SURNAME.code()), false);
        assertThat(input.values()).hasSize(GazetteColumn.columns(true).size());
        assertThat(cell(input, GazetteColumn.NEW_SURNAME)).isEqualTo("Example");
        assertThat(cell(input, GazetteColumn.OLD_SURNAME)).isEqualTo("Sample");
        assertThat(cell(input, GazetteColumn.NEW_FORENAME)).isNull();
    }

    @Test
    void storedTickForTheRemovedEmailOptionIsAcceptedAndChangesNothing() {
        GazetteInput with = GazetteInput.from(named(DeedPollType.Adult, true,
            GazetteColumn.NEW_SURNAME.code(), 27), false);
        GazetteInput without = GazetteInput.from(named(DeedPollType.Adult, true,
            GazetteColumn.NEW_SURNAME.code()), false);
        assertThat(with.values()).hasSize(26).isEqualTo(without.values());
        assertThat(with.values()).noneMatch(value -> "a@example.com".equals(value));
        GazetteInput published = GazetteInput.from(named(DeedPollType.Adult, false, 27), false);
        assertThat(published.values()).hasSize(26).noneMatch(value -> "a@example.com".equals(value));
    }

    @Test
    void minorCustomisedCaseIgnoresTicksForColumnsItsSheetLacks() {
        GazetteInput input = GazetteInput.from(named(DeedPollType.Minor, true,
            GazetteColumn.NEW_FORENAME.code(), GazetteColumn.MARITAL_STATUS.code()), false);
        assertThat(input.values()).hasSize(GazetteColumn.columns(false).size());
        assertThat(cell(input, GazetteColumn.NEW_FORENAME)).isEqualTo("Alex");
        assertThat(cell(input, GazetteColumn.NEW_SURNAME)).isNull();
    }

    @Test
    void publishedCaseWithStaleTicksStillShowsEverything() {
        GazetteInput input = GazetteInput.from(
            named(DeedPollType.Adult, false, GazetteColumn.NEW_SURNAME.code()), false);
        assertThat(cell(input, GazetteColumn.NEW_FORENAME)).isEqualTo("Alex");
    }

    @Test
    void transgenderMinorNeverShowsFirstNamesEvenWhenTheyAreTicked() {
        for (boolean customised : List.of(false, true)) {
            GazetteInput input = GazetteInput.from(named(DeedPollType.MinorTransgender, customised,
                GazetteColumn.NEW_FORENAME.code(), GazetteColumn.NEW_MIDDLE_NAME.code(),
                GazetteColumn.OLD_FORENAME.code(), GazetteColumn.OLD_MIDDLE_NAME.code(),
                GazetteColumn.NEW_SURNAME.code(), GazetteColumn.OLD_SURNAME.code()), false);
            assertThat(cell(input, GazetteColumn.NEW_FORENAME)).isNull();
            assertThat(cell(input, GazetteColumn.NEW_MIDDLE_NAME)).isNull();
            assertThat(cell(input, GazetteColumn.OLD_FORENAME)).isNull();
            assertThat(cell(input, GazetteColumn.OLD_MIDDLE_NAME)).isNull();
            assertThat(cell(input, GazetteColumn.NEW_SURNAME)).isEqualTo("Example");
            assertThat(cell(input, GazetteColumn.OLD_SURNAME)).isEqualTo("Sample");
        }
    }

    @Test
    void anAdultTransgenderCaseHasNoAutomaticRule() {
        GazetteInput input = GazetteInput.from(named(DeedPollType.AdultTransgender, false), false);
        assertThat(cell(input, GazetteColumn.NEW_FORENAME)).isEqualTo("Alex");
    }
}
