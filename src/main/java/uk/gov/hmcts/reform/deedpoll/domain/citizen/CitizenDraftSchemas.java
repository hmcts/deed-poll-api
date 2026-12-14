package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The shape and size of a draft, and nothing else: the journey's own rules stay in the web app until submission.
 *
 * <p>A field name is {@code ^[a-z0-9_]{1,64}$}; a value is a string, a list of strings or a map of strings; the
 * answers of one draft are at most {@link #MAX_ANSWER_BYTES} of JSON in total. Messages name fields and limits,
 * never a value.
 */
public final class CitizenDraftSchemas {

    public static final int MAX_ANSWER_BYTES = 64 * 1024;
    static final int MAX_PROGRESS_ENTRIES = 200;
    static final int MAX_PROGRESS_LENGTH = 128;

    private static final Pattern FIELD_NAME = Pattern.compile("^[a-z0-9_]{1,64}$");

    private CitizenDraftSchemas() {
    }

    /** Checks the names and values of answers (or citizenship) offered, where a null value may be allowed. */
    public static void checkFields(String label, JsonNode fields, boolean nullRemoves) {
        List<FieldError> errors = new ArrayList<>();
        if (fields == null || !fields.isObject()) {
            throw new InvalidInputError("Invalid draft", List.of(new FieldError(label, label + " must be an object")));
        }
        for (Map.Entry<String, JsonNode> entry : fields.properties()) {
            String name = label + "." + entry.getKey();
            if (!FIELD_NAME.matcher(entry.getKey()).matches()) {
                errors.add(new FieldError(label, "A field name must be 1 to 64 characters of a-z, 0-9 and _"));
            } else if (entry.getValue().isNull() && nullRemoves) {
                continue;
            } else if (!validValue(entry.getValue())) {
                errors.add(new FieldError(name, "A value must be text, a list of text or a map of text"));
            }
        }
        if (!errors.isEmpty()) {
            throw new InvalidInputError("Invalid draft", errors);
        }
    }

    /** Refuses a total larger than the cap. */
    public static void checkSize(String label, JsonNode fields) {
        if (fields.toString().getBytes(StandardCharsets.UTF_8).length > MAX_ANSWER_BYTES) {
            throw new InvalidInputError("Invalid draft",
                List.of(new FieldError(label, label + " may total at most " + MAX_ANSWER_BYTES / 1024 + " KiB")));
        }
    }

    /** Pages visited: a bounded list of short text. */
    public static void checkProgress(JsonNode progress) {
        boolean valid = progress != null && progress.isArray() && progress.size() <= MAX_PROGRESS_ENTRIES;
        if (valid) {
            for (JsonNode page : progress) {
                if (!page.isTextual() || !storable(page) || page.asText().isBlank()
                    || page.asText().length() > MAX_PROGRESS_LENGTH) {
                    valid = false;
                    break;
                }
            }
        }
        if (!valid) {
            throw new InvalidInputError("Invalid draft", List.of(new FieldError("progress",
                "progress must be a list of at most " + MAX_PROGRESS_ENTRIES + " page names")));
        }
    }

    /** The answers after a page save: each given field replaces its value, a null removes it. */
    public static ObjectNode merge(ObjectMapper json, JsonNode stored, JsonNode patch) {
        ObjectNode merged = stored != null && stored.isObject() ? ((ObjectNode) stored).deepCopy()
            : json.createObjectNode();
        patch.properties().forEach(entry -> {
            if (entry.getValue().isNull()) {
                merged.remove(entry.getKey());
            } else {
                merged.set(entry.getKey(), entry.getValue());
            }
        });
        return merged;
    }

    /**
     * Postgres jsonb cannot hold a NUL ({@code \u0000}); refuse it here rather than fail the write with a 500.
     */
    private static boolean storable(JsonNode text) {
        return text.asText().indexOf('\u0000') < 0;
    }

    private static boolean validValue(JsonNode value) {
        if (value.isTextual()) {
            return storable(value);
        }
        if (value.isArray()) {
            for (JsonNode item : value) {
                if (!item.isTextual() || !storable(item)) {
                    return false;
                }
            }
            return true;
        }
        if (value.isObject()) {
            for (Map.Entry<String, JsonNode> item : value.properties()) {
                if (item.getKey().indexOf('\u0000') >= 0 || !item.getValue().isTextual()
                    || !storable(item.getValue())) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }
}
