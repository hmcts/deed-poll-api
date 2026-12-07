package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.enums.DynamicsValues;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

class GazettePublicationRuleTest {
    private static final Set<GazetteColumn> FIRST_NAMES = EnumSet.of(GazetteColumn.OLD_FORENAME,
        GazetteColumn.OLD_MIDDLE_NAME, GazetteColumn.NEW_FORENAME, GazetteColumn.NEW_MIDDLE_NAME);

    private static List<Integer> allCodes() {
        return Arrays.stream(GazetteColumn.values()).map(GazetteColumn::code).toList();
    }

    @Test
    void codesAreFixedInDeclarationOrder() {
        GazetteColumn[] columns = GazetteColumn.values();
        assertThat(columns).hasSize(26);
        for (int i = 0; i < columns.length; i++) {
            assertThat(columns[i].code()).as(columns[i].name()).isEqualTo(i + 1);
        }
        assertThat(GazetteColumn.NEW_FORENAME.code()).isEqualTo(5);
        assertThat(GazetteColumn.REPRESENTATIVE_POSTCODE.code()).isEqualTo(26);
    }

    @Test
    void everyCodeHasALabel() {
        // Option 27 (Applicant Email) stays a valid stored value though no sheet has the column any more.
        assertThat(DynamicsValues.GAZETTE_DETAIL_LABEL.keySet()).containsAll(allCodes()).contains(27).hasSize(27);
        assertThat(DynamicsValues.LABELS.get("gazetteDetails")).hasSize(27);
        assertThat(DynamicsValues.LABELS.get("gazettePublication")).containsKeys("Publish", "DoNotPublish",
            "Customise");
    }

    @Test
    void notCustomisedWithholdsNothingExceptTheTransgenderMinorNames() {
        for (DeedPollType type : DeedPollType.values()) {
            Set<GazetteColumn> expected = type == DeedPollType.MinorTransgender ? FIRST_NAMES : Set.of();
            assertThat(GazettePublicationRule.withheld(type, false, allCodes())).as(type.name())
                .isEqualTo(expected);
            assertThat(GazettePublicationRule.withheld(type, false, null)).as(type.name()).isEqualTo(expected);
        }
    }

    @Test
    void customisedWithholdsWhatIsNotTickedOnTheTypesSheet() {
        Set<GazetteColumn> withheld = GazettePublicationRule.withheld(DeedPollType.Adult, true,
            List.of(GazetteColumn.DISPLAY_REFERENCE.code(), GazetteColumn.NEW_SURNAME.code()));
        assertThat(withheld).hasSize(24).doesNotContain(GazetteColumn.DISPLAY_REFERENCE, GazetteColumn.NEW_SURNAME);
        assertThat(GazettePublicationRule.withheld(DeedPollType.AdultTransgender, true, List.of()))
            .hasSize(26);
    }

    @Test
    void ticksTheSheetDoesNotHaveAreIgnored() {
        Set<GazetteColumn> withheld = GazettePublicationRule.withheld(DeedPollType.Minor, true,
            List.of(GazetteColumn.MARITAL_STATUS.code(), GazetteColumn.APPLICANT_POSTCODE.code(),
                GazetteColumn.TYPE.code()));
        assertThat(withheld).hasSize(19).doesNotContain(GazetteColumn.TYPE)
            .doesNotContain(GazetteColumn.MARITAL_STATUS, GazetteColumn.APPLICANT_POSTCODE);
        assertThat(GazettePublicationRule.withheld(DeedPollType.Minor, true, List.of(999)))
            .isEqualTo(GazetteColumn.columns(false).stream().collect(Collectors.toCollection(
                () -> EnumSet.noneOf(GazetteColumn.class))));
    }

    @Test
    void transgenderMinorFirstNamesAreWithheldWhateverIsTicked() {
        assertThat(GazettePublicationRule.withheld(DeedPollType.MinorTransgender, true, allCodes()))
            .isEqualTo(FIRST_NAMES);
        assertThat(GazettePublicationRule.withheld(DeedPollType.MinorTransgender, false, allCodes()))
            .isEqualTo(FIRST_NAMES);
        assertThat(GazettePublicationRule.withheld(DeedPollType.MinorTransgender, true, List.of()))
            .hasSize(20);
        assertThat(GazettePublicationRule.usableDetails(DeedPollType.MinorTransgender)).hasSize(16);
        assertThat(GazettePublicationRule.usableDetails(DeedPollType.Minor)).hasSize(20);
        assertThat(GazettePublicationRule.usableDetails(DeedPollType.Adult)).hasSize(26)
            .doesNotContain(27);
        assertThat(GazettePublicationRule.usableDetails(DeedPollType.Unknown)).isEmpty();
    }

    @Test
    void adultTransgenderHasNoAutomaticRule() {
        assertThat(GazettePublicationRule.withheld(DeedPollType.AdultTransgender, true, allCodes())).isEmpty();
    }

    @Test
    void resultIsAlwaysASubsetOfTheTypesSheet() {
        for (DeedPollType type : DeedPollType.values()) {
            boolean adult = type == DeedPollType.Adult || type == DeedPollType.AdultTransgender;
            boolean hasSheet = adult || type == DeedPollType.Minor || type == DeedPollType.MinorTransgender;
            Set<GazetteColumn> sheet = hasSheet ? Set.copyOf(GazetteColumn.columns(adult)) : Set.of();
            for (boolean customised : new boolean[] {false, true}) {
                for (List<Integer> ticks : List.of(List.<Integer>of(), allCodes(), List.of(1, 5, 11, 19))) {
                    assertThat(sheet).containsAll(GazettePublicationRule.withheld(type, customised, ticks));
                }
            }
        }
    }

    @Test
    void fieldNamesFollowSheetOrder() {
        assertThat(GazettePublicationRule.withheldFields(DeedPollType.MinorTransgender, false, null))
            .containsExactly("newForename", "newMiddleName", "oldForename", "oldMiddleName");
        assertThat(GazettePublicationRule.withheldFields(DeedPollType.Adult, false, null)).isEmpty();
    }
}
