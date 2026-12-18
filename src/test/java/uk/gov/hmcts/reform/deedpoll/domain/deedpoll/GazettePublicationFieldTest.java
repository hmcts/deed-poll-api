package uk.gov.hmcts.reform.deedpoll.domain.deedpoll;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.GazettePublication;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The derived, writable {@code gazettePublication} and the details it carries.
 */
class GazettePublicationFieldTest {

    private static Map<String, Object> raw(Object... keysAndValues) {
        Map<String, Object> raw = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            raw.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return raw;
    }

    @ParameterizedTest(name = "publish={0} customised={1} reads {2}")
    @CsvSource({"true,false,Publish", "false,false,DoNotPublish", "true,true,Customise", "false,true,DoNotPublish"})
    @DisplayName("is read from the two stored columns, not publishing being DoNotPublish whatever else is set")
    void readsAllThreeValues(boolean publish, boolean customised, GazettePublication expected) {
        DeedPoll record = new DeedPoll();
        record.setPublishToLondonGazette(publish);
        record.setGazetteCustomised(customised);

        assertThat(DeedPollFields.readAll(record)).containsEntry("gazettePublication", expected);
    }

    @ParameterizedTest(name = "{0} writes publish={1} customised={2}")
    @CsvSource({"Publish,true,false", "DoNotPublish,false,false", "Customise,true,true"})
    @DisplayName("writes both columns, from the member or from its name")
    void writesBothColumns(GazettePublication choice, boolean publish, boolean customised) {
        for (Object value : List.of(choice, choice.name())) {
            DeedPoll record = new DeedPoll();
            record.setPublishToLondonGazette(!publish);
            record.setGazetteCustomised(!customised);

            DeedPollFields.write(record, "gazettePublication", value);

            assertThat(record.isPublishToLondonGazette()).isEqualTo(publish);
            assertThat(record.isGazetteCustomised()).isEqualTo(customised);
        }
    }

    @Test
    @DisplayName("is writable and readable, and the customise flag is neither, nor are the new fields queryable")
    void isDeclaredAsDecided() {
        assertThat(DeedPollFields.isWritable("gazettePublication")).isTrue();
        assertThat(DeedPollFields.isWritable("gazetteDetails")).isTrue();
        assertThat(DeedPollFields.readableFields()).contains("gazettePublication", "gazetteDetails")
            .doesNotContain("gazetteCustomised");
        assertThat(DeedPollFields.isWritable("gazetteCustomised")).isFalse();
        assertThat(DeedPollFields.queryableFields()).doesNotContain("gazettePublication", "gazetteDetails")
            .contains("publishToLondonGazette");
        assertThatThrownBy(() -> CaseQuery.parse(List.of("gazettePublication:is:Customise")))
            .isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> CaseSort.parse("gazettePublication")).isInstanceOf(InvalidInputError.class);
    }

    @Test
    @DisplayName("a patch with only the choice also carries the boolean, so every gate reads one fact")
    void choiceCarriesTheBoolean() {
        assertThat(DeedPollSchemas.parseUpdate(raw("gazettePublication", "DoNotPublish")).values())
            .containsEntry("gazettePublication", GazettePublication.DoNotPublish)
            .containsEntry("publishToLondonGazette", false);
        assertThat(DeedPollSchemas.parseUpdate(raw("gazettePublication", "Customise")).values())
            .containsEntry("publishToLondonGazette", true);
    }

    @Test
    @DisplayName("a patch whose boolean contradicts the choice is a 400 on gazettePublication")
    void contradictionIsRefused() {
        assertThatThrownBy(() -> DeedPollSchemas.parseUpdate(
            raw("gazettePublication", "Publish", "publishToLondonGazette", false)))
            .isInstanceOfSatisfying(InvalidInputError.class, error -> assertThat(error.errors())
                .extracting(FieldError::field).containsExactly("gazettePublication"));
        assertThat(DeedPollSchemas.parseUpdate(
            raw("gazettePublication", "DoNotPublish", "publishToLondonGazette", false)).values())
            .containsEntry("publishToLondonGazette", false);
    }

    @Test
    @DisplayName("a patch with only the old boolean behaves as it did, and an unknown choice or null is refused")
    void theOldBooleanStillWorks() {
        assertThat(DeedPollSchemas.parseUpdate(raw("publishToLondonGazette", false)).values())
            .containsOnlyKeys("publishToLondonGazette");
        assertThatThrownBy(() -> DeedPollSchemas.parseUpdate(raw("gazettePublication", "Maybe")))
            .isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> DeedPollSchemas.parseUpdate(raw("gazettePublication", null)))
            .isInstanceOf(InvalidInputError.class);
    }

    @Test
    @DisplayName("gazetteDetails is a list of whole numbers, written to the column and read back")
    void detailsRoundTrip() {
        DeedPollPatch patch = DeedPollSchemas.parseUpdate(raw("gazetteDetails", List.of(1, 5, 12)));
        DeedPoll record = new DeedPoll();

        patch.applyTo(record);

        assertThat(record.getGazetteDetails()).containsExactly(1, 5, 12);
        assertThatThrownBy(() -> DeedPollSchemas.parseUpdate(raw("gazetteDetails", List.of("1"))))
            .isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> DeedPollSchemas.parseUpdate(raw("gazetteDetails", null)))
            .isInstanceOf(InvalidInputError.class);
    }
}
