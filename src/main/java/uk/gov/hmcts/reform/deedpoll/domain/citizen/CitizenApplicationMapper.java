package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.databind.JsonNode;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollPatch;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollSchemas;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a draft's answers and citizenship record into the patch a new case is created from.
 *
 * <p>Pure: no database, no clock (the day received is passed in), and no value ever reaches an error, a message or a
 * log line. A draft that does not map is refused with {@link InvalidInputError} naming journey fields only. The rules
 * are {@link CitizenAnswerMapping}'s table. Progress (the pages visited) is navigation state, never evidence, and is
 * not read.
 *
 * <p>This checks that the answers are well-formed and map to columns; whether the resulting case is complete is the
 * submission validation's question, asked on the patch it returns.
 */
public final class CitizenApplicationMapper {

    private static final String ANSWERS = "answers";
    private static final String UNKNOWN = "Unknown";
    private static final String ADDRESS_FIELD = "applicantsaddress_address_1";
    private static final String EMAIL_FIELD = "submittersemailaddress_email_1";
    private static final String REQUIRED = "This answer is required";

    static final String DECLARATION = "By ticking this box, I declare that all the information provided is true and "
        + "documents provided are genuine";
    static final String OWN_NAME = "Yes, I am changing my own name";

    // Nothing but the @ separates the two sides, so the match is linear; hasDottedDomain checks the domain.
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@,;<>()\\[\\]\"]+@([^\\s@,;<>()\\[\\]\"]+)$");
    private static final int EMAIL_MAX = 256;
    private static final int TELEPHONE_MAX = 50;
    private static final int ADDRESS_PART_MAX = 100;
    private static final int POSTCODE_MAX = 10;
    private static final Set<String> HOME_NATIONS = Set.of(
        "england", "scotland", "wales", "northern ireland", "uk", "united kingdom", "great britain");

    private static final Map<String, String> MARITAL = Map.of(
        "Single, never married and never registered in a civil partnership", "Single",
        "Married/civil partnership", "MarriedCivilPartnership",
        "Widowed", "Widowed",
        "Divorced/civil partnership dissolved", "DivorcedDissolved");
    private static final Map<String, String> NATIONALITY = Map.of(
        "British citizen", "BritishCitizen",
        "British dependent territories citizen", "BritishDependantTerritoriesCitizen",
        "Commonwealth citizen", "CommonwealthCitizen",
        "None of these", UNKNOWN);
    private static final Map<String, String> SECTION = Map.of(
        "Section 1 (1)", "Section1",
        "Section 11 (1)", "Section11",
        "Section 37 (1)", "Section37",
        "Section 6 (1)", "Section6");
    /** Case column back to the journey field a refusal names. */
    private static final Map<String, String> JOURNEY_FIELD = Map.ofEntries(
        Map.entry("newForename", "ajnewname_text_1"), Map.entry("newMiddleName", "ajnewname_text_2"),
        Map.entry("newSurname", "ajnewname_text_3"), Map.entry("oldForename", "ajoldname_text_1"),
        Map.entry("oldMiddleName", "ajoldname_text_2"), Map.entry("oldSurname", "ajoldname_text_3"),
        Map.entry("applicantAddress1", ADDRESS_FIELD),
        Map.entry("applicantAddress2", ADDRESS_FIELD),
        Map.entry("applicantTownCity", ADDRESS_FIELD),
        Map.entry("applicantPostcode", ADDRESS_FIELD),
        Map.entry("applicantEmail", EMAIL_FIELD),
        Map.entry("applicantTelephone", "contacttelephonenumber_number_1"),
        Map.entry("maritalStatus", "ajcurrentstatus_radios_1"), Map.entry("nationality", "ajnationality_radios_1"),
        Map.entry("type", "journeytype_radios_1"));

    private CitizenApplicationMapper() {
    }

    /**
     * The case a draft describes.
     *
     * @param answers the draft's answers
     * @param citizenship the draft's citizenship record, or null or empty if the applicant has none
     * @param received the day the application is received, which fixes the reference's year
     * @throws InvalidInputError naming the journey fields that do not map, never their values
     */
    public static DeedPollPatch toPatch(JsonNode answers, JsonNode citizenship, LocalDate received) {
        Collector problems = new Collector();
        Map<String, Object> fields = new LinkedHashMap<>();
        JsonNode given = answers == null || !answers.isObject() ? null : answers;
        if (given == null) {
            throw new InvalidInputError("The application is not complete",
                List.of(new FieldError(ANSWERS, "There are no answers")));
        }
        given.fieldNames().forEachRemaining(name -> {
            if (!CitizenAnswerMapping.entries().containsKey(name)) {
                problems.add("answers." + name, "This answer is not part of the application");
            }
        });

        journeyType(given, fields, problems);
        ownName(given, problems);
        text(given, "ajnewname_text_1", "newForename", true, fields, problems);
        text(given, "ajnewname_text_2", "newMiddleName", false, fields, problems);
        text(given, "ajnewname_text_3", "newSurname", true, fields, problems);
        text(given, "ajoldname_text_1", "oldForename", true, fields, problems);
        text(given, "ajoldname_text_2", "oldMiddleName", false, fields, problems);
        text(given, "ajoldname_text_3", "oldSurname", true, fields, problems);
        address(given.get(ADDRESS_FIELD), fields, problems);
        choice(given, "ajcurrentstatus_radios_1", "maritalStatus", MARITAL, fields, problems);
        choice(given, "ajnationality_radios_1", "nationality", NATIONALITY, fields, problems);
        declaration(given.get("ajconsent_checkboxes_1"), problems);
        email(given, fields, problems);
        bounded(given, "contacttelephonenumber_number_1", "applicantTelephone", TELEPHONE_MAX, fields, problems);
        fields.put("nationalitySection", section(citizenship, problems));

        if (problems.errors.isEmpty()) {
            fields.put("postCounter", "Online");
            fields.put("inPerson", false);
            fields.put("dateReceived", received.toString());
            try {
                return DeedPollSchemas.parseCreate(fields);
            } catch (InvalidInputError refused) {
                refused.errors().forEach(error -> problems.add(
                    JOURNEY_FIELD.getOrDefault(error.field(), ANSWERS), "This answer is not valid"));
            }
        }
        throw new InvalidInputError("The application cannot be turned into a case", problems.errors);
    }

    /**
     * The journey field a case column's refusal is reported under, or {@code answers} when none is known.
     */
    public static String journeyField(String column) {
        return JOURNEY_FIELD.getOrDefault(column, ANSWERS);
    }

    /** The correspondence email address of an application, if it holds a usable one. Never logged. */
    public static Optional<String> correspondenceEmail(JsonNode answers) {
        if (answers == null || !answers.isObject()) {
            return Optional.empty();
        }
        JsonNode value = answers.get(EMAIL_FIELD);
        if (value == null || !value.isTextual()) {
            return Optional.empty();
        }
        String address = value.asText().trim();
        boolean usable = address.length() <= EMAIL_MAX && hasDottedDomain(address);
        return usable ? Optional.of(address) : Optional.empty();
    }

    private static void journeyType(JsonNode answers, Map<String, Object> fields, Collector problems) {
        String field = "journeytype_radios_1";
        String value = scalar(answers, field);
        if (value == null) {
            problems.add(field, REQUIRED);
        } else if ("Adult".equals(value)) {
            fields.put("type", "Adult");
        } else {
            problems.add(field, "Only an adult's own application can be submitted online");
        }
    }

    private static void ownName(JsonNode answers, Collector problems) {
        String field = "ajyourself_radios_1";
        String value = scalar(answers, field);
        if (value == null) {
            problems.add(field, REQUIRED);
        } else if (!OWN_NAME.equals(value)) {
            problems.add(field, "Only an application for your own name can be submitted online");
        }
    }

    private static void text(JsonNode answers, String field, String column, boolean required,
                             Map<String, Object> fields, Collector problems) {
        String value = scalar(answers, field);
        if (value == null || value.isBlank()) {
            if (required) {
                problems.add(field, REQUIRED);
            } else if (answers.has(field) && !answers.get(field).isTextual()) {
                problems.add(field, "This answer is not valid");
            }
            return;
        }
        fields.put(column, value.trim());
    }

    private static void bounded(JsonNode answers, String field, String column, int max,
                                Map<String, Object> fields, Collector problems) {
        String value = scalar(answers, field);
        if (value == null || value.isBlank()) {
            problems.add(field, REQUIRED);
        } else if (value.trim().length() > max) {
            problems.add(field, "This answer is too long");
        } else {
            fields.put(column, value.trim());
        }
    }

    private static void email(JsonNode answers, Map<String, Object> fields, Collector problems) {
        String field = EMAIL_FIELD;
        if (scalar(answers, field) == null || scalar(answers, field).isBlank()) {
            problems.add(field, REQUIRED);
        } else if (correspondenceEmail(answers).isEmpty()) {
            problems.add(field, "Enter an email address in the correct format");
        } else {
            fields.put("applicantEmail", correspondenceEmail(answers).orElseThrow());
        }
    }

    private static void choice(JsonNode answers, String field, String column, Map<String, String> options,
                               Map<String, Object> fields, Collector problems) {
        String value = scalar(answers, field);
        if (value == null) {
            problems.add(field, REQUIRED);
        } else if (!options.containsKey(value)) {
            problems.add(field, "This answer is not one of the choices");
        } else {
            fields.put(column, options.get(value));
        }
    }

    /**
     * The declaration is agreed when the answer holds its sentence: as the one string a single ticked checkbox posts,
     * or inside a list. deed-poll-web stores a single ticked box as the string (2026-12-13: a paid demo application's
     * submit was refused because only a list was read), so both shapes are the citizen's agreement.
     */
    private static void declaration(JsonNode value, Collector problems) {
        String field = "ajconsent_checkboxes_1";
        boolean declared = value != null && value.isTextual() && DECLARATION.equals(value.asText());
        if (value != null && value.isArray()) {
            for (JsonNode item : value) {
                declared |= item.isTextual() && DECLARATION.equals(item.asText());
            }
        }
        if (!declared) {
            problems.add(field, "The declaration must be agreed to");
        }
    }

    private static void address(JsonNode value, Map<String, Object> fields, Collector problems) {
        String field = ADDRESS_FIELD;
        if (value == null || !value.isObject()) {
            problems.add(field, REQUIRED);
            return;
        }
        String line1 = part(value, "address_line_one");
        String line2 = part(value, "address_line_two");
        String city = part(value, "city");
        String county = part(value, "county");
        String postcode = part(value, "postcode");
        String country = part(value, "country");
        boolean missing = line1.isEmpty() || city.isEmpty() || postcode.isEmpty() || country.isEmpty();
        boolean tooLong = postcode.length() > POSTCODE_MAX
            || List.of(line1, line2, city, county, country).stream().anyMatch(p -> p.length() > ADDRESS_PART_MAX);
        if (missing || tooLong) {
            problems.add(field, missing ? "The address is incomplete" : "A part of the address is too long");
            return;
        }
        List<String> second = new ArrayList<>();
        for (String extra : List.of(line2, county)) {
            if (!extra.isEmpty()) {
                second.add(extra);
            }
        }
        if (!HOME_NATIONS.contains(country.toLowerCase(Locale.ROOT))) {
            second.add(country);
        }
        fields.put("applicantAddress1", line1);
        if (!second.isEmpty()) {
            fields.put("applicantAddress2", String.join(", ", second));
        }
        fields.put("applicantTownCity", city);
        fields.put("applicantPostcode", postcode);
    }

    private static String section(JsonNode citizenship, Collector problems) {
        if (citizenship == null || !citizenship.isObject() || !citizenship.hasNonNull("section")) {
            return UNKNOWN;
        }
        JsonNode section = citizenship.get("section");
        String mapped = section.isTextual() ? SECTION.get(section.asText()) : null;
        if (mapped == null) {
            problems.add("citizenship.section", "This answer is not one of the choices");
            return UNKNOWN;
        }
        return mapped;
    }

    private static String part(JsonNode address, String key) {
        JsonNode value = address.get(key);
        return value != null && value.isTextual() ? value.asText().trim() : "";
    }

    private static String scalar(JsonNode answers, String field) {
        JsonNode value = answers.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }

    private static final class Collector {
        private final List<FieldError> errors = new ArrayList<>();

        void add(String field, String message) {
            errors.add(new FieldError(field, message));
        }
    }

    /** A domain with at least one dot, and no empty label. */
    private static boolean hasDottedDomain(String address) {
        Matcher match = EMAIL.matcher(address);
        if (!match.matches()) {
            return false;
        }
        String domain = match.group(1);
        return domain.indexOf('.') > 0 && !domain.endsWith(".") && !domain.contains("..");
    }
}
