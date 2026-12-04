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
                if (usable != null && !usable.equals(ticked)) {
                    patch.put("gazetteDetails", usable);
                }
            }
            default -> throw new IllegalStateException();
        }
        return patch;
    }

    /** The refusals for the merged record, empty when it is acceptable. */
    static List<FieldError> errors(ValidationInput merged) {
        List<FieldError> errors = new ArrayList<>();
        if (choice(merged) == GazettePublication.Customise) {
            List<Integer> usable = usable(merged);
            // A type with no sheet cannot be judged, and a create may not name its type yet.
            if (usable != null && usable.isEmpty()) {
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

    /** The ticked details the type's sheet can publish, in sheet order, or null when the type is unknown or has no sheet. */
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
