package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** Every group's stored names and which layouts hold it, and how a batch's stored kinds name its layout. */
class GazetteLayoutTest {

    static Stream<Arguments> groups() {
        return Stream.of(
            Arguments.of(GazetteGroup.ADULT_NOT_REFERRED, "adult-not-referred", "gazette-adult-not-referred.xlsx",
                "adult_not_referred_spreadsheet", true, false,
                EnumSet.of(GazetteLayout.THREE_SHEETS, GazetteLayout.FOUR_SHEETS)),
            Arguments.of(GazetteGroup.ADULT_REFERRED, "adult-referred", "gazette-adult-referred.xlsx",
                "adult_referred_spreadsheet", true, true,
                EnumSet.of(GazetteLayout.THREE_SHEETS, GazetteLayout.FOUR_SHEETS)),
            Arguments.of(GazetteGroup.MINORS, "minors", "gazette-minors.xlsx", "minors_spreadsheet", false, false,
                EnumSet.of(GazetteLayout.THREE_SHEETS)),
            Arguments.of(GazetteGroup.MINOR_REFERRED, "minor-referred", "gazette-minor-referred.xlsx",
                "minor_referred_spreadsheet", false, true, EnumSet.of(GazetteLayout.FOUR_SHEETS)),
            Arguments.of(GazetteGroup.MINOR_NOT_REFERRED, "minor-not-referred", "gazette-minor-not-referred.xlsx",
                "minor_not_referred_spreadsheet", false, false, EnumSet.of(GazetteLayout.FOUR_SHEETS)));
    }

    @ParameterizedTest
    @MethodSource("groups")
    void everyGroupsNamesLayoutAndHoldingLayouts(GazetteGroup group, String key, String filename, String placeholder,
                                                 boolean adultLayout, boolean referred, Set<GazetteLayout> layouts) {
        assertThat(group.key()).isEqualTo(key);
        assertThat(group.filename()).isEqualTo(filename);
        assertThat(group.placeholder()).isEqualTo(placeholder);
        assertThat(group.adultLayout()).isEqualTo(adultLayout);
        assertThat(group.referred()).isEqualTo(referred);
        assertThat(Arrays.stream(GazetteLayout.values()).filter(layout -> layout.groups().contains(group)))
            .containsExactlyInAnyOrderElementsOf(layouts);
        assertThat(GazetteGroup.fromKey(key)).contains(group);
        assertThat(GazetteGroup.fromFilename(filename)).contains(group);
    }

    @Test
    void theTableCoversEveryGroup() {
        assertThat(groups().map(arguments -> arguments.get()[0])).containsExactlyInAnyOrder(
            (Object[]) GazetteGroup.values());
    }

    @Test
    void eachLayoutsOrderAndTemplateKey() {
        assertThat(GazetteLayout.THREE_SHEETS.groups()).containsExactly(GazetteGroup.ADULT_NOT_REFERRED,
            GazetteGroup.ADULT_REFERRED, GazetteGroup.MINORS);
        assertThat(GazetteLayout.THREE_SHEETS.templateKey()).isEqualTo("gazette");
        assertThat(GazetteLayout.FOUR_SHEETS.groups()).containsExactly(GazetteGroup.ADULT_REFERRED,
            GazetteGroup.ADULT_NOT_REFERRED, GazetteGroup.MINOR_REFERRED, GazetteGroup.MINOR_NOT_REFERRED);
        assertThat(GazetteLayout.FOUR_SHEETS.templateKey()).isEqualTo("gazette-four-sheets");
    }

    @Test
    void newBatchOnlyEverUsesThreeSheetGroupsAndEveryMinorIsInMinors() {
        assertThat(GazetteGroup.forNewBatch(true, true)).isEqualTo(GazetteGroup.ADULT_REFERRED);
        assertThat(GazetteGroup.forNewBatch(true, false)).isEqualTo(GazetteGroup.ADULT_NOT_REFERRED);
        assertThat(GazetteGroup.forNewBatch(false, true)).isEqualTo(GazetteGroup.MINORS);
        assertThat(GazetteGroup.forNewBatch(false, false)).isEqualTo(GazetteGroup.MINORS);
    }

    static Stream<Arguments> storedKinds() {
        return Stream.of(
            Arguments.of(Set.of("adult-not-referred", "adult-referred", "minors"),
                Optional.of(GazetteLayout.THREE_SHEETS)),
            Arguments.of(Set.of("minors"), Optional.of(GazetteLayout.THREE_SHEETS)),
            Arguments.of(Set.of("adult-referred", "adult-not-referred", "minor-referred", "minor-not-referred"),
                Optional.of(GazetteLayout.FOUR_SHEETS)),
            Arguments.of(Set.of("minor-not-referred"), Optional.of(GazetteLayout.FOUR_SHEETS)),
            Arguments.of(Set.of("adult-not-referred", "adult-referred"), Optional.of(GazetteLayout.THREE_SHEETS)),
            Arguments.of(Set.of("adult-referred"), Optional.of(GazetteLayout.THREE_SHEETS)),
            Arguments.of(Set.of("adult", "minor"), Optional.empty()),
            Arguments.of(Set.of("adult"), Optional.empty()),
            Arguments.of(Set.of("adult-referred", "adult"), Optional.empty()),
            Arguments.of(Set.of("minors", "minor-referred"), Optional.empty()),
            Arguments.of(Set.of("adult-not-referred", "minors", "minor-not-referred"), Optional.empty()),
            Arguments.of(Set.of("unknown"), Optional.empty()),
            Arguments.of(Set.of(), Optional.empty()));
    }

    @ParameterizedTest
    @MethodSource("storedKinds")
    void storedKindsNameTheirLayout(Set<String> kinds, Optional<GazetteLayout> expected) {
        assertThat(GazetteLayout.of(kinds)).isEqualTo(expected);
    }

    @Test
    void noKindsAtAllIsNoLayout() {
        assertThat(GazetteLayout.of(null)).isEmpty();
    }
}
