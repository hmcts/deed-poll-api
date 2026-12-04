package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Which sheet columns are withheld from a case's Gazette row.
 *
 * <p>The one rule shared by the sheet and by what the api publishes to the reviewer, so the two cannot
 * disagree. It has no database in it.
 */
public final class GazettePublicationRule {
    /** A transgender minor never has first names published, whatever the caseworker ticked. */
    private static final Set<GazetteColumn> TRANSGENDER_MINOR_FIRST_NAMES = EnumSet.of(
        GazetteColumn.OLD_FORENAME, GazetteColumn.OLD_MIDDLE_NAME,
        GazetteColumn.NEW_FORENAME, GazetteColumn.NEW_MIDDLE_NAME);

    private GazettePublicationRule() {
    }

    /**
     * The columns withheld, always a subset of the type's sheet columns.
     *
     * <p>When customised, a column the type's sheet has but {@code details} does not tick is withheld; a
     * tick for a column the sheet lacks is ignored. A type with no sheet withholds nothing.
     */
    static Set<GazetteColumn> withheld(DeedPollType type, boolean customised, Collection<Integer> details) {
        Set<GazetteColumn> out = EnumSet.noneOf(GazetteColumn.class);
        Boolean adult = isAdult(type);
        if (adult == null) {
            return out;
        }
        List<GazetteColumn> sheet = GazetteColumn.columns(adult);
        if (customised) {
            Set<Integer> ticked = details == null ? Set.of() : Set.copyOf(details);
            for (GazetteColumn column : sheet) {
                if (!ticked.contains(column.code())) {
                    out.add(column);
                }
            }
        }
        if (type == DeedPollType.MinorTransgender) {
            out.addAll(TRANSGENDER_MINOR_FIRST_NAMES);
        }
        return out;
    }

    /** The case-field names of the withheld columns, in sheet order, for the reviewer. */
    public static List<String> withheldFields(DeedPollType type, boolean customised, Collection<Integer> details) {
        Set<GazetteColumn> withheld = withheld(type, customised, details);
        return List.of(GazetteColumn.values()).stream().filter(withheld::contains)
            .map(GazetteColumn::field).toList();
    }

    /** The option numbers a customised case of this type can carry: its sheet less the fixed blanks. */
    public static Set<Integer> usableDetails(DeedPollType type) {
        Boolean adult = isAdult(type);
        Set<Integer> out = new TreeSet<>();
        if (adult == null) {
            return out;
        }
        for (GazetteColumn column : GazetteColumn.columns(adult)) {
            if (type != DeedPollType.MinorTransgender || !TRANSGENDER_MINOR_FIRST_NAMES.contains(column)) {
                out.add(column.code());
            }
        }
        return out;
    }

    private static Boolean isAdult(DeedPollType type) {
        if (type == null) {
            return null;
        }
        return switch (type) {
            case Adult, AdultTransgender -> Boolean.TRUE;
            case Minor, MinorTransgender -> Boolean.FALSE;
            default -> null;
        };
    }
}
