package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.databind.JsonNode;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollPatch;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollSchemas;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.OnlineCaseFields;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Period;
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
 *
 * <p>Two routes (plan 20261214-citizen-minor-journey): an adult's, and a parent's application for a minor, chosen by
 * {@code journeytype_radios_1}. Each refuses, by name, the answers that write a column of the other route (decision
 * 9), so a stale adult name or address is never filed on a minor's case, nor the reverse. With no known route neither
 * set is refused: the type's refusal is enough. On the minor route the person with parental responsibility is the
 * submitter, the contact on the applicant columns and the case's representative, and the minor's age is derived from
 * the date of birth as at the day received.
 */
public final class CitizenApplicationMapper {

    private static final String ANSWERS = "answers";
    private static final String UNKNOWN = "Unknown";
    private static final String ADDRESS_FIELD = "applicantsaddress_address_1";
    private static final String EMAIL_FIELD = "submittersemailaddress_email_1";
    private static final String REP_NAME_FIELD = "legalrepresentative_text_1";
    private static final String REP_EMAIL_FIELD = "legalrepresentative_email_1";
    private static final String REP_ADDRESS_FIELD = "legalrepresentative_address_1";
    private static final List<String> REP_FIELDS = List.of(REP_NAME_FIELD, REP_EMAIL_FIELD, REP_ADDRESS_FIELD);
    private static final String REQUIRED = "This answer is required";
    private static final String NOT_A_CHOICE = "This answer is not one of the choices";
    private static final String OFF_ROUTE = "This answer is not part of this application";
    private static final String TOO_LONG = "This answer is too long";
    private static final String JOURNEY_TYPE_FIELD = "journeytype_radios_1";
    private static final String ADULT = "Adult";
    private static final String MINOR = "Minor";
    private static final String YES = "Yes";
    private static final String NO = "No";

    private static final String PARENT_ADDRESS_FIELD = "parentsdetails_address_1";
    private static final String PARENT_FORENAMES_FIELD = "parentsdetails_text_5";
    private static final String SECOND_PARENT_FIELD = "parentsdetails_radios_1";
    private static final String MINOR_MARITAL_FIELD = "minorsmaritalstatus_radios_1";
    static final String MINOR_DATE_OF_BIRTH_FIELD = "minorsdateofbirthandstatus_date_1";
    private static final List<String> SECOND_PARENT_FIELDS = List.of("additionalparentdetails_text_1",
        "additionalparentdetails_text_2", "additionalparentdetails_text_3", "additionalparentdetails_text_4");
    static final String CONSIDERATIONS_FIELD = "courtconsideration_checkboxes_1";
    static final String CONSIDERATION_DETAILS_FIELD = "courtconsideration_textarea_1";
    /** The exclusive "No, there is nothing else", stored as the empty list. */
    static final String NOTHING_TO_CONSIDER = "None";
    /**
     * The reasons the court may be asked to consider, in the order they are stored: each the name of the
     * {@code ReferralReason} member it stands for (plan 20261217-citizen-court-consideration, decision 1).
     */
    static final List<String> CONSIDERATION_REASONS = List.of("NonPublication", "DomesticAbuse",
        "SeparatedOrEstranged", "DeclarantRequirementsNotMet", "Other");
    /** The referral notes cap, so the citizen's words always fit a referral's notes whole (decision 2). */
    static final int CONSIDERATION_DETAILS_MAX = 1000;
    private static final Pattern LINE_BREAK = Pattern.compile("\\r\\n?");
    private static final int MAJORITY = 18;
    private static final int YEAR_MIN = 1000;
    private static final Pattern DATE_PART = Pattern.compile("^\\d{1,4}$");

    /** Answers that write a column of the adult route, or are its structured answers: refused on a minor's. */
    private static final List<String> ADULT_ONLY = List.of("ajyourself_radios_1", REP_NAME_FIELD, REP_EMAIL_FIELD,
        REP_ADDRESS_FIELD, "ajnewname_text_1", "ajnewname_text_2", "ajnewname_text_3", "ajoldname_text_1",
        "ajoldname_text_2", "ajoldname_text_3", ADDRESS_FIELD, "ajcurrentstatus_radios_1", "dateofbirth_date_1");
    /** Answers of the minor route: refused on an adult's. The minor's consent letter is an upload, on any route. */
    private static final List<String> MINOR_ONLY = List.of(PARENT_FORENAMES_FIELD, "parentsdetails_text_6",
        "parentsdetails_text_4", "parentsdetails_text_2", PARENT_ADDRESS_FIELD, SECOND_PARENT_FIELD,
        "additionalparentdetails_text_1", "additionalparentdetails_text_2", "additionalparentdetails_text_3",
        "additionalparentdetails_text_4", "minorsnewname_text_1", "minorsnewname_text_2", "minorsnewname_text_3",
        "minorsoldname_text_1", "minorsoldname_text_2", "minorsoldname_text_3", MINOR_MARITAL_FIELD,
        MINOR_DATE_OF_BIRTH_FIELD, "onbehalfofminordeclaration_checkboxes_1");

    static final String DECLARATION = "By ticking this box, I declare that all the information provided is true and "
        + "documents provided are genuine";
    static final String MINOR_DECLARATION = "By ticking this box I/we hereby declare on behalf of the minor that "
        + "I/we agree to the above statements.";
    static final String OWN_NAME = "Yes, I am changing my own name";
    static final String LEGAL_REPRESENTATIVE = "No, I am a legal representative changing a client's name";
    static final String ON_BEHALF = "No, I am completing this form on behalf of someone else, who is unable to "
        + "complete the form";

    // Nothing but the @ separates the two sides, so the match is linear; hasDottedDomain checks the domain.
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@,;<>()\\[\\]\"]+@([^\\s@,;<>()\\[\\]\"]+)$");
    private static final int EMAIL_MAX = 256;
    private static final int TELEPHONE_MAX = 50;
    private static final int REP_NAME_MAX = 100;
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
        Map.entry("representativeName", REP_NAME_FIELD),
        Map.entry("representativeEmail", REP_EMAIL_FIELD),
        Map.entry("representativeAddress1", REP_ADDRESS_FIELD),
        Map.entry("representativeAddress2", REP_ADDRESS_FIELD),
        Map.entry("representativeTownCity", REP_ADDRESS_FIELD),
        Map.entry("representativePostcode", REP_ADDRESS_FIELD),
        Map.entry("maritalStatus", "ajcurrentstatus_radios_1"), Map.entry("nationality", "ajnationality_radios_1"),
        Map.entry("type", JOURNEY_TYPE_FIELD));
    /**
     * The minor route's overrides of {@link #JOURNEY_FIELD} (decision 13).
     */
    private static final Map<String, String> MINOR_JOURNEY_FIELD = Map.ofEntries(
        Map.entry("newForename", "minorsnewname_text_1"), Map.entry("newMiddleName", "minorsnewname_text_2"),
        Map.entry("newSurname", "minorsnewname_text_3"), Map.entry("oldForename", "minorsoldname_text_1"),
        Map.entry("oldMiddleName", "minorsoldname_text_2"), Map.entry("oldSurname", "minorsoldname_text_3"),
        Map.entry("applicantAddress1", PARENT_ADDRESS_FIELD),
        Map.entry("applicantAddress2", PARENT_ADDRESS_FIELD),
        Map.entry("applicantTownCity", PARENT_ADDRESS_FIELD),
        Map.entry("applicantPostcode", PARENT_ADDRESS_FIELD),
        Map.entry("representativeName", PARENT_FORENAMES_FIELD),
        Map.entry("representativeAddress1", PARENT_ADDRESS_FIELD),
        Map.entry("representativeAddress2", PARENT_ADDRESS_FIELD),
        Map.entry("representativeTownCity", PARENT_ADDRESS_FIELD),
        Map.entry("representativePostcode", PARENT_ADDRESS_FIELD),
        Map.entry("maritalStatus", MINOR_MARITAL_FIELD),
        Map.entry("ageOfMinor", MINOR_DATE_OF_BIRTH_FIELD),
        Map.entry("ageOfMinorMonths", MINOR_DATE_OF_BIRTH_FIELD),
        Map.entry("minorDateOfBirth", MINOR_DATE_OF_BIRTH_FIELD),
        Map.entry("parents", PARENT_FORENAMES_FIELD));

    /**
     * A minor's date of birth and their age on the day received.
     *
     * @param age the years and the months past the last birthday
     */
    public record MinorAge(LocalDate dateOfBirth, Period age) {
    }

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

        String route = journeyType(given, fields, problems);
        // Columns no write body accepts (DeedPollSchemas strips them), so they are set on the parsed patch.
        Map<String, Object> citizenOnly = new LinkedHashMap<>();
        if (ADULT.equals(route)) {
            adult(given, fields, problems);
            refuseAny(given, MINOR_ONLY, problems);
        } else if (MINOR.equals(route)) {
            minor(given, received, fields, citizenOnly, problems);
            refuseAny(given, ADULT_ONLY, problems);
        }
        choice(given, "ajnationality_radios_1", "nationality", NATIONALITY, fields, problems);
        declaration(given, "ajconsent_checkboxes_1", DECLARATION, problems);
        email(given, EMAIL_FIELD, "applicantEmail", fields, problems);
        bounded(given, "contacttelephonenumber_number_1", "applicantTelephone", TELEPHONE_MAX, fields, problems);
        fields.put("nationalitySection", section(citizenship, problems));
        considerations(given, citizenOnly, problems);

        if (problems.errors.isEmpty()) {
            fields.put("postCounter", "Online");
            fields.put("inPerson", false);
            fields.put("dateReceived", received.toString());
            DeedPollType type = MINOR.equals(route) ? DeedPollType.Minor : DeedPollType.Adult;
            try {
                DeedPollPatch patch = DeedPollSchemas.parseCreate(fields);
                citizenOnly.forEach(patch::set);
                return patch;
            } catch (InvalidInputError refused) {
                refused.errors().forEach(error -> problems.add(
                    journeyField(error.field(), type), "This answer is not valid"));
            }
        }
        throw new InvalidInputError("The application cannot be turned into a case", problems.errors);
    }

    private static void adult(JsonNode answers, Map<String, Object> fields, Collector problems) {
        whoseName(answers, fields, problems);
        text(answers, "ajnewname_text_1", "newForename", true, fields, problems);
        text(answers, "ajnewname_text_2", "newMiddleName", false, fields, problems);
        text(answers, "ajnewname_text_3", "newSurname", true, fields, problems);
        text(answers, "ajoldname_text_1", "oldForename", true, fields, problems);
        text(answers, "ajoldname_text_2", "oldMiddleName", false, fields, problems);
        text(answers, "ajoldname_text_3", "oldSurname", true, fields, problems);
        address(answers, ADDRESS_FIELD, List.of("applicant"), fields, problems);
        choice(answers, "ajcurrentstatus_radios_1", "maritalStatus", MARITAL, fields, problems);
    }

    /**
     * The minor route: the minor's names, the person with parental responsibility (the contact, on the applicant
     * columns, and the representative), an optional second person, the marital gate, the age and the minor's
     * declaration.
     */
    private static void minor(JsonNode answers, LocalDate received, Map<String, Object> fields,
                              Map<String, Object> citizenOnly, Collector problems) {
        text(answers, "minorsnewname_text_1", "newForename", true, fields, problems);
        text(answers, "minorsnewname_text_2", "newMiddleName", false, fields, problems);
        text(answers, "minorsnewname_text_3", "newSurname", true, fields, problems);
        text(answers, "minorsoldname_text_1", "oldForename", true, fields, problems);
        text(answers, "minorsoldname_text_2", "oldMiddleName", false, fields, problems);
        text(answers, "minorsoldname_text_3", "oldSurname", true, fields, problems);

        Optional<String> parent = fullName(answers, PARENT_FORENAMES_FIELD, "parentsdetails_text_6",
            "parentsdetails_text_4", problems);
        bounded(answers, "parentsdetails_text_2", "parentRelationship", ADDRESS_PART_MAX, citizenOnly, problems);
        address(answers, PARENT_ADDRESS_FIELD, List.of("applicant", "representative"), fields, problems);
        Optional<String> second = secondParent(answers, citizenOnly, problems);
        parent.ifPresent(name -> {
            fields.put("representativeName", name);
            fields.put("parents", second.map(other -> name + " and " + other).orElse(name));
        });

        String marital = scalar(answers, MINOR_MARITAL_FIELD);
        if (marital == null) {
            problems.add(MINOR_MARITAL_FIELD, REQUIRED);
        } else if (YES.equals(marital)) {
            problems.add(MINOR_MARITAL_FIELD,
                "A minor who is or has been married or in a civil partnership must apply as an adult");
        } else if (NO.equals(marital)) {
            fields.put("maritalStatus", "Single");
        } else {
            problems.add(MINOR_MARITAL_FIELD, NOT_A_CHOICE);
        }

        MinorAge age = minorAge(answers, received, problems);
        if (age != null) {
            fields.put("minorDateOfBirth", age.dateOfBirth().toString());
            fields.put("ageOfMinor", age.age().getYears());
            fields.put("ageOfMinorMonths", age.age().getMonths());
        }
        declaration(answers, "onbehalfofminordeclaration_checkboxes_1", MINOR_DECLARATION, problems);
    }

    /**
     * What the citizen asked the court to consider (plan 20261217-citizen-court-consideration, decisions 2 to 4), on
     * either route. Absent, both columns stay null (never asked) and the details are refused; {@code None} alone is the
     * empty list and refuses the details; otherwise the ticked reasons in {@link #CONSIDERATION_REASONS}'s order, with
     * the details required. A single ticked box may arrive as one string, as the declaration's does.
     */
    private static void considerations(JsonNode answers, Map<String, Object> citizenOnly, Collector problems) {
        JsonNode value = answers.get(CONSIDERATIONS_FIELD);
        if (value == null || value.isNull()) {
            refuseUnlessBlank(answers, CONSIDERATION_DETAILS_FIELD, problems);
            return;
        }
        List<String> ticked = ticks(value);
        if (ticked == null) {
            problems.add(CONSIDERATIONS_FIELD, "This answer is not valid");
            return;
        }
        if (ticked.isEmpty()) {
            problems.add(CONSIDERATIONS_FIELD, REQUIRED);
            return;
        }
        boolean known = ticked.stream()
            .allMatch(tick -> NOTHING_TO_CONSIDER.equals(tick) || CONSIDERATION_REASONS.contains(tick));
        if (!known) {
            problems.add(CONSIDERATIONS_FIELD, NOT_A_CHOICE);
            return;
        }
        if (Set.copyOf(ticked).size() != ticked.size()) {
            problems.add(CONSIDERATIONS_FIELD, "This answer is selected more than once");
            return;
        }
        if (ticked.contains(NOTHING_TO_CONSIDER)) {
            if (ticked.size() > 1) {
                problems.add(CONSIDERATIONS_FIELD,
                    "'No, there is nothing else' cannot be selected with another answer");
                return;
            }
            refuseUnlessBlank(answers, CONSIDERATION_DETAILS_FIELD, problems);
            citizenOnly.put(OnlineCaseFields.CITIZEN_CONSIDERATIONS, List.of());
            return;
        }
        String details = scalar(answers, CONSIDERATION_DETAILS_FIELD);
        // Required is judged on what would be stored: trim() also drops control characters isBlank() keeps, and an
        // empty stored text would fail V69's CHECK at submit after payment start had accepted it.
        String trimmed = details == null ? "" : LINE_BREAK.matcher(details.trim()).replaceAll("\n");
        if (trimmed.isEmpty()) {
            problems.add(CONSIDERATION_DETAILS_FIELD, REQUIRED);
            return;
        }
        if (trimmed.length() > CONSIDERATION_DETAILS_MAX) {
            problems.add(CONSIDERATION_DETAILS_FIELD, "This answer must be 1,000 characters or fewer");
            return;
        }
        citizenOnly.put(OnlineCaseFields.CITIZEN_CONSIDERATIONS,
            CONSIDERATION_REASONS.stream().filter(ticked::contains).toList());
        citizenOnly.put(OnlineCaseFields.CITIZEN_CONSIDERATION_DETAILS, trimmed);
    }

    /** The ticked values, or null when the answer is neither text nor a list of text. */
    private static List<String> ticks(JsonNode value) {
        if (value.isTextual()) {
            return List.of(value.asText());
        }
        if (!value.isArray()) {
            return null;
        }
        List<String> ticked = new ArrayList<>();
        for (JsonNode item : value) {
            if (!item.isTextual()) {
                return null;
            }
            ticked.add(item.asText());
        }
        return ticked;
    }

    /** Refuses an answer as off-route unless it is absent, null or blank text. */
    private static void refuseUnlessBlank(JsonNode answers, String field, Collector problems) {
        JsonNode value = answers.get(field);
        boolean blank = value == null || value.isNull() || value.isTextual() && value.asText().isBlank();
        if (!blank) {
            problems.add(field, OFF_ROUTE);
        }
    }

    /** The second person with parental responsibility's full name, when there is one; their relationship is kept. */
    private static Optional<String> secondParent(JsonNode answers, Map<String, Object> citizenOnly,
                                                 Collector problems) {
        String hasSecond = scalar(answers, SECOND_PARENT_FIELD);
        if (hasSecond == null) {
            problems.add(SECOND_PARENT_FIELD, REQUIRED);
        } else if (YES.equals(hasSecond)) {
            Optional<String> name = fullName(answers, SECOND_PARENT_FIELDS.get(0), SECOND_PARENT_FIELDS.get(1),
                SECOND_PARENT_FIELDS.get(2), problems);
            bounded(answers, SECOND_PARENT_FIELDS.get(3), "secondParentRelationship", ADDRESS_PART_MAX, citizenOnly,
                problems);
            name.ifPresent(full -> citizenOnly.put("secondParentName", full));
            return name;
        } else if (NO.equals(hasSecond)) {
            refuseAny(answers, SECOND_PARENT_FIELDS, problems);
        } else {
            problems.add(SECOND_PARENT_FIELD, NOT_A_CHOICE);
        }
        return Optional.empty();
    }

    /**
     * A person's forenames, middle names and surname, trimmed, each at most 100 characters, blanks skipped and joined
     * with single spaces; empty when any part is refused.
     */
    private static Optional<String> fullName(JsonNode answers, String forenames, String middle, String surname,
                                             Collector problems) {
        final int before = problems.errors.size();
        Map<String, Object> parts = new LinkedHashMap<>();
        bounded(answers, forenames, forenames, ADDRESS_PART_MAX, parts, problems);
        optionalBounded(answers, middle, ADDRESS_PART_MAX, parts, problems);
        bounded(answers, surname, surname, ADDRESS_PART_MAX, parts, problems);
        if (problems.errors.size() != before) {
            return Optional.empty();
        }
        List<String> words = new ArrayList<>();
        for (Object part : parts.values()) {
            words.addAll(List.of(((String) part).split("\\s+")));
        }
        return Optional.of(String.join(" ", words));
    }

    /**
     * The minor's date of birth and age on {@code received}, or empty when the date is missing or is not a real
     * date before the minor's 18th birthday and no later than {@code received}. The same rule submit maps by.
     */
    public static Optional<MinorAge> minorAge(JsonNode answers, LocalDate received) {
        if (answers == null || !answers.isObject()) {
            return Optional.empty();
        }
        return Optional.ofNullable(minorAge(answers, received, new Collector()));
    }

    /**
     * The date is parsed as deed-poll-web's {@code parseDateParts}: {@code day}, {@code month} and {@code year},
     * each text of 1 to 4 digits, a year of at least 1000 and a real calendar date.
     */
    private static MinorAge minorAge(JsonNode answers, LocalDate received, Collector problems) {
        JsonNode value = answers.get(MINOR_DATE_OF_BIRTH_FIELD);
        if (value == null || value.isNull()) {
            problems.add(MINOR_DATE_OF_BIRTH_FIELD, REQUIRED);
            return null;
        }
        LocalDate born = date(value);
        if (born == null) {
            problems.add(MINOR_DATE_OF_BIRTH_FIELD, "Enter a real date of birth");
            return null;
        }
        if (born.isAfter(received)) {
            problems.add(MINOR_DATE_OF_BIRTH_FIELD, "The date of birth must be in the past");
            return null;
        }
        Period age = Period.between(born, received);
        if (age.getYears() >= MAJORITY) {
            problems.add(MINOR_DATE_OF_BIRTH_FIELD,
                "The minor must be under 18 on the day the application is received");
            return null;
        }
        return new MinorAge(born, age);
    }

    private static LocalDate date(JsonNode value) {
        if (!value.isObject()) {
            return null;
        }
        Integer day = datePart(value, "day");
        Integer month = datePart(value, "month");
        Integer year = datePart(value, "year");
        if (day == null || month == null || year == null || year < YEAR_MIN) {
            return null;
        }
        try {
            return LocalDate.of(year, month, day);
        } catch (DateTimeException notReal) {
            return null;
        }
    }

    private static Integer datePart(JsonNode date, String key) {
        JsonNode part = date.get(key);
        if (part == null || !part.isTextual() || !DATE_PART.matcher(part.asText()).matches()) {
            return null;
        }
        return Integer.valueOf(part.asText());
    }

    private static void refuseAny(JsonNode answers, List<String> names, Collector problems) {
        names.stream().filter(answers::has).forEach(name -> problems.add(name, OFF_ROUTE));
    }

    /**
     * The journey field a case column's refusal is reported under, on the route a case of {@code type} took, or
     * {@code answers} when none is known.
     */
    public static String journeyField(String column, DeedPollType type) {
        String minorField = type == DeedPollType.Minor ? MINOR_JOURNEY_FIELD.get(column) : null;
        return minorField != null ? minorField : JOURNEY_FIELD.getOrDefault(column, ANSWERS);
    }

    /** The correspondence email address of an application, if it holds a usable one. Never logged. */
    public static Optional<String> correspondenceEmail(JsonNode answers) {
        if (answers == null || !answers.isObject()) {
            return Optional.empty();
        }
        return emailAt(answers, EMAIL_FIELD);
    }

    private static Optional<String> emailAt(JsonNode answers, String field) {
        JsonNode value = answers.get(field);
        if (value == null || !value.isTextual()) {
            return Optional.empty();
        }
        String address = value.asText().trim();
        boolean usable = address.length() <= EMAIL_MAX && hasDottedDomain(address);
        return usable ? Optional.of(address) : Optional.empty();
    }

    /**
     * The route, {@code Adult} or {@code Minor}, or null when the answer is missing or not a choice.
     */
    private static String journeyType(JsonNode answers, Map<String, Object> fields, Collector problems) {
        String value = scalar(answers, JOURNEY_TYPE_FIELD);
        if (value == null) {
            problems.add(JOURNEY_TYPE_FIELD, REQUIRED);
        } else if (ADULT.equals(value) || MINOR.equals(value)) {
            fields.put("type", value);
            return value;
        } else {
            problems.add(JOURNEY_TYPE_FIELD, NOT_A_CHOICE);
        }
        return null;
    }

    /**
     * Whose name is changing. Changing one's own name takes no "Your details" answers, and refuses them, so a stale
     * representative is never filed on an own-name case; a legal representative and someone completing the form on
     * another's behalf both give their name, email and address, which fill the case's representative columns.
     */
    private static void whoseName(JsonNode answers, Map<String, Object> fields, Collector problems) {
        String field = "ajyourself_radios_1";
        String value = scalar(answers, field);
        if (value == null) {
            problems.add(field, REQUIRED);
        } else if (OWN_NAME.equals(value)) {
            refuseAny(answers, REP_FIELDS, problems);
        } else if (LEGAL_REPRESENTATIVE.equals(value) || ON_BEHALF.equals(value)) {
            bounded(answers, REP_NAME_FIELD, "representativeName", REP_NAME_MAX, fields, problems);
            email(answers, REP_EMAIL_FIELD, "representativeEmail", fields, problems);
            address(answers, REP_ADDRESS_FIELD, List.of("representative"), fields, problems);
        } else {
            problems.add(field, NOT_A_CHOICE);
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
            problems.add(field, TOO_LONG);
        } else {
            fields.put(column, value.trim());
        }
    }

    /**
     * An optional answer, trimmed and at most {@code max} characters; blank is not stored.
     */
    private static void optionalBounded(JsonNode answers, String field, int max, Map<String, Object> fields,
                                        Collector problems) {
        JsonNode value = answers.get(field);
        if (value == null || value.isNull()) {
            return;
        }
        if (!value.isTextual()) {
            problems.add(field, "This answer is not valid");
        } else if (value.asText().trim().length() > max) {
            problems.add(field, TOO_LONG);
        } else if (!value.asText().isBlank()) {
            fields.put(field, value.asText().trim());
        }
    }

    private static void email(JsonNode answers, String field, String column, Map<String, Object> fields,
                              Collector problems) {
        Optional<String> address = emailAt(answers, field);
        if (scalar(answers, field) == null || scalar(answers, field).isBlank()) {
            problems.add(field, REQUIRED);
        } else if (address.isEmpty()) {
            problems.add(field, "Enter an email address in the correct format");
        } else {
            fields.put(column, address.orElseThrow());
        }
    }

    private static void choice(JsonNode answers, String field, String column, Map<String, String> options,
                               Map<String, Object> fields, Collector problems) {
        String value = scalar(answers, field);
        if (value == null) {
            problems.add(field, REQUIRED);
        } else if (!options.containsKey(value)) {
            problems.add(field, NOT_A_CHOICE);
        } else {
            fields.put(column, options.get(value));
        }
    }

    /**
     * The declaration is agreed when the answer holds its sentence: as the one string a single ticked checkbox posts,
     * or inside a list. deed-poll-web stores a single ticked box as the string (2026-12-13: a paid demo application's
     * submit was refused because only a list was read), so both shapes are the citizen's agreement.
     */
    private static void declaration(JsonNode answers, String field, String sentence, Collector problems) {
        JsonNode value = answers.get(field);
        boolean declared = value != null && value.isTextual() && sentence.equals(value.asText());
        if (value != null && value.isArray()) {
            for (JsonNode item : value) {
                declared |= item.isTextual() && sentence.equals(item.asText());
            }
        }
        if (!declared) {
            problems.add(field, "The declaration must be agreed to");
        }
    }

    /**
     * One journey address answer onto the four columns named each {@code prefix} + Address1, Address2, TownCity and
     * Postcode.
     */
    private static void address(JsonNode answers, String field, List<String> prefixes, Map<String, Object> fields,
                                Collector problems) {
        JsonNode value = answers.get(field);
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
        for (String prefix : prefixes) {
            fields.put(prefix + "Address1", line1);
            if (!second.isEmpty()) {
                fields.put(prefix + "Address2", String.join(", ", second));
            }
            fields.put(prefix + "TownCity", city);
            fields.put(prefix + "Postcode", postcode);
        }
    }

    private static String section(JsonNode citizenship, Collector problems) {
        if (citizenship == null || !citizenship.isObject() || !citizenship.hasNonNull("section")) {
            return UNKNOWN;
        }
        JsonNode section = citizenship.get("section");
        String mapped = section.isTextual() ? SECTION.get(section.asText()) : null;
        if (mapped == null) {
            problems.add("citizenship.section", NOT_A_CHOICE);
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
