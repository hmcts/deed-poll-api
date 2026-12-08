package uk.gov.hmcts.reform.deedpoll.domain.deedpoll;

import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazettePublicationRule;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;
import uk.gov.hmcts.reform.deedpoll.entity.enums.GazettePublication;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Write-path gate for the Gazette publication choice and the details ticked under Customise.
 *
 * <p>NOT a port. Both halves read the MERGED record, so a patch that only ticks, only changes the type or only
 * changes the choice is judged against what the case will hold, and the clearing and the refusal cannot disagree
 * about order: the refusal asks what the gate would leave, not what the patch said.
 */
final class GazetteChoiceGate {
    /**
     * Addressed to {@code gazetteDetails}, in the caseworker's words.
     */
    static final String NOTHING_TICKED = "Tick at least one detail to publish, or choose Do not publish.";

    /**
     * Addressed to {@code gazetteDetails}: a code that names no column of the Gazette sheet.
     */
    static final String UNKNOWN_DETAIL = "Choose the details to publish from the list.";

    private GazetteChoiceGate() {
    }

    /**
     * The patch that leaves the stored choice and details coherent, empty when nothing needs to move.
     *
     * <p>Do not publish clears the customisation and its details, Publish clears the details, and Customise
     * drops the ticks its type's sheet cannot publish. A change is emitted only where a value differs, so an
     * untouched case adds no audit row.
     */
    static Map<String, Object> clearing(ValidationInput merged) {
        Map<String, Object> patch = new LinkedHashMap<>();
        List<Integer> ticked = details(merged);
        switch (choice(merged)) {
            case DoNotPublish -> {
                if (DeedPollFields.asType(GazettePublication.class, merged.get("gazettePublication"))
                    != GazettePublication.DoNotPublish) {
                    patch.put("gazettePublication", GazettePublication.DoNotPublish);
                }
                if (!ticked.isEmpty()) {
                    patch.put("gazetteDetails", List.of());
                }
            }
            case Publish -> {
                if (!ticked.isEmpty()) {
                    patch.put("gazetteDetails", List.of());
                }
            }
            case Customise -> {
                List<Integer> usable = usable(merged);
                if (usable != null) {
                    // The removed option 27 stays a valid stored tick (ADR-0014): keep it, or the stored
                    // record would become Customise with nothing ticked and refuse the next edit.
                    List<Integer> kept = new ArrayList<>(usable);
                    if (ticked.contains(REMOVED_EMAIL_OPTION)) {
                        kept.add(REMOVED_EMAIL_OPTION);
                    }
                    if (!kept.equals(ticked)) {
                        patch.put("gazetteDetails", kept);
                    }
                }
            }
            default -> throw new IllegalStateException();
        }
        return patch;
    }

    /** The Applicant Email option, no longer a sheet column: a stored tick stays valid and is ignored (ADR-0014). */
    private static final int REMOVED_EMAIL_OPTION = 27;

    /**
     * The refusals for the merged record, empty when it is acceptable.
     *
     * <p>A code that is not one of the sheet's columns is refused whatever the choice, so a mistyped number is told
     * rather than silently dropped. Customise with nothing usable is refused, and where the type is not yet known or
     * has no sheet (so no tick can be judged unusable) it still needs at least one valid tick.
     */
    static List<FieldError> errors(ValidationInput merged) {
        List<FieldError> errors = new ArrayList<>();
        Set<Integer> known = new TreeSet<>(GazettePublicationRule.usableDetails(DeedPollType.Adult));
        known.add(REMOVED_EMAIL_OPTION);
        if (!known.containsAll(details(merged))) {
            errors.add(new FieldError("gazetteDetails", UNKNOWN_DETAIL));
        } else if (choice(merged) == GazettePublication.Customise) {
            List<Integer> usable = usable(merged);
            // A stored tick for the removed option 27 stays valid (ADR-0014), so it must not make an existing
            // customised case uneditable even though it publishes nothing.
            boolean legacyTick = details(merged).contains(REMOVED_EMAIL_OPTION);
            if (!legacyTick && (usable == null ? details(merged) : usable).isEmpty()) {
                errors.add(new FieldError("gazetteDetails", NOTHING_TICKED));
            }
        }
        return errors;
    }

    /**
     * The choice the merged record makes. The boolean decides first, as the ready list reads it alone, so a
     * patch from today's admin that sends only {@code publishToLondonGazette} is honoured over a stale choice.
     */
    private static GazettePublication choice(ValidationInput merged) {
        if (Boolean.FALSE.equals(merged.publishToLondonGazette())) {
            return GazettePublication.DoNotPublish;
        }
        GazettePublication read = DeedPollFields.asType(GazettePublication.class, merged.get("gazettePublication"));
        return read == GazettePublication.Customise ? read : GazettePublication.Publish;
    }

    private static List<Integer> details(ValidationInput merged) {
        Object raw = merged.get("gazetteDetails");
        return raw == null ? List.of() : FormValues.toIntList(raw);
    }

    /**
     * The ticked details the type's sheet can publish, in sheet order, or null when the type is unknown or has none.
     */
    private static List<Integer> usable(ValidationInput merged) {
        DeedPollType type = merged.type();
        if (type == null) {
            return null;
        }
        Set<Integer> allowed = GazettePublicationRule.usableDetails(type);
        if (allowed.isEmpty()) {
            return null;
        }
        return details(merged).stream().filter(allowed::contains).distinct().sorted().toList();
    }
}
