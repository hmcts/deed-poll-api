package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CitizenDraftSchemasTest {

    private final ObjectMapper json = new ObjectMapper();

    private JsonNode parse(String text) throws Exception {
        return json.readTree(text);
    }

    @Test
    void refusesANulCharacterPostgresCannotStore() throws Exception {
        assertThatThrownBy(() -> CitizenDraftSchemas.checkFields("answers", parse("{\"a\":\"x\\u0000y\"}"), false))
            .isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> CitizenDraftSchemas.checkFields("answers", parse("{\"a\":[\"x\\u0000\"]}"), false))
            .isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> CitizenDraftSchemas.checkFields(
            "answers", parse("{\"a\":{\"k\":\"\\u0000\"}}"), false))
            .isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> CitizenDraftSchemas.checkFields(
            "answers", parse("{\"a\":{\"\\u0000\":\"x\"}}"), false))
            .isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> CitizenDraftSchemas.checkProgress(parse("[\"p\\u0000\"]")))
            .isInstanceOf(InvalidInputError.class);
    }

    @Test
    void fieldNameBoundaries() throws Exception {
        String ok = "a".repeat(64);
        assertThatCode(() -> CitizenDraftSchemas.checkFields("answers", parse("{\"" + ok + "\":\"v\"}"), false))
            .doesNotThrowAnyException();
        assertThatThrownBy(() -> CitizenDraftSchemas.checkFields("answers",
            parse("{\"" + ok + "a\":\"v\"}"), false)).isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> CitizenDraftSchemas.checkFields("answers", parse("{\"\":\"v\"}"), false))
            .isInstanceOf(InvalidInputError.class);
    }

    @Test
    void nullIsRemovalOnlyWhereAllowed() throws Exception {
        assertThatCode(() -> CitizenDraftSchemas.checkFields("answers", parse("{\"a\":null}"), true))
            .doesNotThrowAnyException();
        assertThatThrownBy(() -> CitizenDraftSchemas.checkFields("answers", parse("{\"a\":null}"), false))
            .isInstanceOf(InvalidInputError.class);
    }

    @Test
    void progressBoundaries() throws Exception {
        assertThatCode(() -> CitizenDraftSchemas.checkProgress(parse("[\"" + "p".repeat(128) + "\"]")))
            .doesNotThrowAnyException();
        assertThatThrownBy(() -> CitizenDraftSchemas.checkProgress(parse("[\"" + "p".repeat(129) + "\"]")))
            .isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> CitizenDraftSchemas.checkProgress(parse("[\" \"]")))
            .isInstanceOf(InvalidInputError.class);
        assertThatThrownBy(() -> CitizenDraftSchemas.checkProgress(parse("{}")))
            .isInstanceOf(InvalidInputError.class);
        String many = "[" + "\"p\",".repeat(200) + "\"p\"]";
        assertThatThrownBy(() -> CitizenDraftSchemas.checkProgress(parse(many))).isInstanceOf(InvalidInputError.class);
    }

    @Test
    void sizeCapCountsBytesNotCharacters() throws Exception {
        String twoByte = "é".repeat(fewCharsManyBytes());
        JsonNode over = parse("{\"a\":\"" + twoByte + "\"}");
        assertThatThrownBy(() -> CitizenDraftSchemas.checkSize("answers", over)).isInstanceOf(InvalidInputError.class);
        JsonNode under = parse("{\"a\":\"" + "x".repeat(1000) + "\"}");
        assertThatCode(() -> CitizenDraftSchemas.checkSize("answers", under)).doesNotThrowAnyException();
    }

    private static int fewCharsManyBytes() {
        // fewer characters than the cap, more bytes than it
        return CitizenDraftSchemas.MAX_ANSWER_BYTES / 2 + 100;
    }
}
