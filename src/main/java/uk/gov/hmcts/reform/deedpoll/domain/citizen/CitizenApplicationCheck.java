package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollPatch;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollValidation;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.ValidationInput;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Draft;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * Whether a draft would become a case: its answers map and the case they make is complete. Submit asks it before the
 * payment gate, and payment start asks it before any payment is created (plan 20261213, decision 6), so a citizen is
 * never asked to pay for a draft submit would refuse. A refusal is an {@link InvalidInputError} naming journey fields
 * only, never a value.
 */
final class CitizenApplicationCheck {

    private static final ZoneId LONDON = ZoneId.of("Europe/London");

    private CitizenApplicationCheck() {
    }

    /**
     * The draft's mapped patch, received today in London.
     *
     * @throws InvalidInputError when an answer does not map or the case would be incomplete
     */
    static DeedPollPatch patchOf(Draft draft, ObjectMapper json) {
        JsonNode answers = parse(json, draft.answers());
        JsonNode citizenship = draft.citizenship() == null ? NullNode.instance : parse(json, draft.citizenship());
        DeedPollPatch patch = CitizenApplicationMapper.toPatch(answers, citizenship, LocalDate.now(LONDON));
        DeedPoll candidate = new DeedPoll();
        patch.copy().coerceDates().applyTo(candidate);
        List<FieldError> missing = DeedPollValidation.validate(ValidationInput.from(candidate));
        if (!missing.isEmpty()) {
            throw new InvalidInputError("The application is not complete", missing.stream()
                .map(error -> new FieldError(CitizenApplicationMapper.journeyField(error.field()), error.message()))
                .distinct().toList());
        }
        return patch;
    }

    private static JsonNode parse(ObjectMapper json, String text) {
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A stored draft column is not JSON", e);
        }
    }
}
