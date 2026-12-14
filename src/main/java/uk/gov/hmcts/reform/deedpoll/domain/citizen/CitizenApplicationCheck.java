package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollFields;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollPatch;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollValidation;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.ValidationInput;
import uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Draft;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Whether a draft would become a case: its answers map and the case they make is complete. Submit asks it before the
 * payment gate, and payment start asks it before any payment is created (plan 20261213, decision 6), so a citizen is
 * never asked to pay for a draft submit would refuse. A refusal is an {@link InvalidInputError} naming journey fields
 * only, never a value.
 *
 * <p><strong>Required evidence</strong> (plan 20261214-citizen-5a, decision 6): the draft must hold a live file for
 * every upload page its route reaches. In deed-poll-web's journey (origin/master 545b921, 2026-12-14) every adult
 * branch reaches {@code /ajuploadsupporting} (through {@code /citizenshipsection} and {@code /ajuploadsupportinginfo}),
 * and only the on-behalf answer of {@code /ajyourself} reaches {@code /consentlettertolodgeonbehalfofanadult}. The
 * minor route (plan 20261214-citizen-minor-journey, decision 7; journey-map §5 at web origin/master 314a714, and web's
 * minor journey plan, which web origin/master 9e49028 has not yet built) reaches {@code /ajuploadsupporting} through
 * {@code /onbehalfofminordeclaration} and the minor supporting-documents page, never the adult consent letter, and
 * reaches the minor's consent letter only when the minor is 16 or 17. That age is read from the mapped patch, so it is
 * the age as at the same day received the mapping used, and a check across midnight cannot disagree with itself.
 */
final class CitizenApplicationCheck {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");
    private static final String WHOSE_NAME_FIELD = "ajyourself_radios_1";
    /** The age from which a minor must send their own consent letter (decision 7). */
    private static final int CONSENT_AGE = 16;
    static final String EVIDENCE_REQUIRED = "Upload at least one file";

    private CitizenApplicationCheck() {
    }

    /**
     * The draft's mapped patch, received today in London.
     *
     * @param held the upload fields for which the draft holds at least one live file
     * @throws InvalidInputError when an answer does not map, the case would be incomplete or a required upload field
     *     holds no file
     */
    static DeedPollPatch patchOf(Draft draft, ObjectMapper json, Set<EvidenceField> held) {
        JsonNode answers = parse(json, draft.answers());
        JsonNode citizenship = draft.citizenship() == null ? NullNode.instance : parse(json, draft.citizenship());
        DeedPollPatch patch = CitizenApplicationMapper.toPatch(answers, citizenship, LocalDate.now(LONDON));
        DeedPoll candidate = new DeedPoll();
        patch.copy().coerceDates().applyTo(candidate);
        DeedPollType type = DeedPollFields.asType(DeedPollType.class, patch.get("type"));
        List<FieldError> missing = new ArrayList<>(DeedPollValidation.validate(ValidationInput.from(candidate)).stream()
            .map(error -> new FieldError(CitizenApplicationMapper.journeyField(error.field(), type), error.message()))
            .distinct().toList());
        missing.addAll(missingEvidence(answers, patch, held));
        if (!missing.isEmpty()) {
            throw new InvalidInputError("The application is not complete", missing);
        }
        return patch;
    }

    /**
     * The upload fields the draft's route requires, as the journey states them: the supporting documents always, the
     * adult consent letter on the adult on-behalf branch only, and the minor's consent letter when the case is a
     * minor's aged 16 or 17.
     *
     * @param patch the case {@link #patchOf} mapped from these answers
     */
    static Set<EvidenceField> requiredEvidence(JsonNode answers, DeedPollPatch patch) {
        Set<EvidenceField> required = EnumSet.of(EvidenceField.SUPPORTING_DOCUMENTS);
        DeedPollType type = DeedPollFields.asType(DeedPollType.class, patch.get("type"));
        if (type == DeedPollType.Minor) {
            Integer age = DeedPollFields.asType(Integer.class, patch.get("ageOfMinor"));
            if (age != null && age >= CONSENT_AGE) {
                required.add(EvidenceField.MINOR_CONSENT_LETTER);
            }
            return required;
        }
        JsonNode whose = answers.get(WHOSE_NAME_FIELD);
        if (whose != null && CitizenApplicationMapper.ON_BEHALF.equals(whose.asText())) {
            required.add(EvidenceField.CONSENT_LETTER);
        }
        return required;
    }

    /**
     * Re-asks the evidence rule alone, under submit's lock on the draft.
     *
     * @param patch the patch {@link #patchOf} made from this draft; the caller's revision check guarantees the locked
     *     draft's answers are the ones it was made from
     */
    static void requireEvidence(Draft draft, ObjectMapper json, DeedPollPatch patch, Set<EvidenceField> held) {
        List<FieldError> missing = missingEvidence(parse(json, draft.answers()), patch, held);
        if (!missing.isEmpty()) {
            throw new InvalidInputError("The application is not complete", missing);
        }
    }

    private static List<FieldError> missingEvidence(JsonNode answers, DeedPollPatch patch,
                                                    Set<EvidenceField> held) {
        return requiredEvidence(answers, patch).stream().filter(field -> !held.contains(field))
            .map(field -> new FieldError(field.wireName(), EVIDENCE_REQUIRED)).toList();
    }

    private static JsonNode parse(ObjectMapper json, String text) {
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A stored draft column is not JSON", e);
        }
    }
}
