package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Every answer field of the citizen journey, and what becomes of it: the case column it fills or the reason it is not
 * stored. This table is the specification of {@link CitizenApplicationMapper}, and
 * {@code docs/CITIZEN-ANSWER-MAPPING.md} and the pinned journey field list are both held to it by tests, so a field
 * added to the journey fails the build until somebody decides what happens to it.
 */
public final class CitizenAnswerMapping {

    /** What the converter does with one answer field. */
    public record Entry(String field, String target, String rule) {
        public boolean stored() {
            return !target.equals(NOT_STORED);
        }
    }

    private static final String REQUIRED_TRIMMED = "Required, trimmed.";
    private static final String ADULT_ONLY = " Adult route only; refused on the minor route.";
    private static final String MINOR_ONLY = " Minor route only; refused on the adult route.";
    private static final String PARENT_NAME = "parents, representativeName";
    private static final String SECOND_PARENT_NAME = "parents, secondParentName";
    private static final String NAME_PART = ", trimmed, at most 100 characters; part of the person's full name "
        + "(blanks skipped, single spaces).";
    private static final String CITIZENSHIP_INPUT = "An input to the citizenship section, which is stored.";

    /** The target of a field that is read or checked but writes no column. */
    public static final String NOT_STORED = "-";

    private static final Map<String, Entry> ENTRIES = build();

    private CitizenAnswerMapping() {
    }

    /** Every journey answer field, in the order the journey asks them. */
    public static Map<String, Entry> entries() {
        return ENTRIES;
    }

    private static Map<String, Entry> build() {
        Map<String, Entry> table = new LinkedHashMap<>();
        add(table,
            "journeytype_radios_1", "type", "Required: Adult becomes Adult and Minor becomes Minor (never "
            + "MinorTransgender); anything else is refused. It chooses the route, and each route refuses the other's "
            + "answers by name.");
        add(table,
            "ajyourself_radios_1", NOT_STORED, "Required: changing my own name, a legal representative changing a "
            + "client's name, or completing the form on behalf of someone unable to; anything else is refused. The "
            + "two latter branches require the three 'Your details' answers, and changing one's own name refuses "
            + "them. No column records the branch." + ADULT_ONLY);
        add(table,
            "consentlettertolodgeonbehalfofanadult_multiupload_1", NOT_STORED, "The answer's list is never read. "
            + "The files are the draft's own uploads under this field; the on-behalf branch requires at least one, "
            + "and submit queues them for the case as 'Consent letter to lodge on behalf of an adult'.");
        add(table,
            "legalrepresentative_text_1", "representativeName", "Required on the legal-representative and "
            + "on-behalf branches, trimmed, at most 100 characters; refused on changing one's own name."
            + ADULT_ONLY);
        add(table,
            "legalrepresentative_email_1", "representativeEmail", "Required on the legal-representative and "
            + "on-behalf branches, trimmed, at most 256 characters, one address (the submitter's email rule); "
            + "refused on changing one's own name." + ADULT_ONLY);
        add(table,
            "legalrepresentative_address_1", "representativeAddress1, representativeAddress2, "
            + "representativeTownCity, representativePostcode", "Required on the legal-representative and "
            + "on-behalf branches, by the applicant's address rule onto the representative columns; refused on "
            + "changing one's own name." + ADULT_ONLY);
        add(table,
            "ajnewname_text_1", "newForename", REQUIRED_TRIMMED + ADULT_ONLY);
        add(table,
            "ajnewname_text_2", "newMiddleName", "Optional, trimmed; blank is not stored." + ADULT_ONLY);
        add(table,
            "ajnewname_text_3", "newSurname", REQUIRED_TRIMMED + ADULT_ONLY);
        add(table,
            "ajoldname_text_1", "oldForename", REQUIRED_TRIMMED + ADULT_ONLY);
        add(table,
            "ajoldname_text_2", "oldMiddleName", "Optional, trimmed; blank is not stored." + ADULT_ONLY);
        add(table,
            "ajoldname_text_3", "oldSurname", REQUIRED_TRIMMED + ADULT_ONLY);
        add(table,
            "applicantsaddress_address_1", "applicantAddress1, applicantAddress2, applicantTownCity, "
            + "applicantPostcode", "line one to applicantAddress1; line two, county and a country outside England, "
            + "Scotland, Wales, Northern Ireland and the UK joined with ', ' to applicantAddress2; city to "
            + "applicantTownCity; postcode to applicantPostcode. Line one, city, postcode and country are required."
            + ADULT_ONLY);
        add(table,
            "ajcurrentstatus_radios_1", "maritalStatus", "The four captured sentences become Single, "
            + "MarriedCivilPartnership, Widowed and DivorcedDissolved." + ADULT_ONLY);
        addMinorRows(table);
        add(table,
            "ajnationality_radios_1", "nationality", "British citizen, British dependent territories citizen and "
            + "Commonwealth citizen become their members; 'None of these' becomes Unknown.");
        add(table,
            "ajuploadsupporting_multiupload_1", NOT_STORED, "The answer's list is never read. The files are the "
            + "draft's own uploads under this field; every branch requires at least one, and submit queues them for "
            + "the case as 'Other Supporting Document'.");
        add(table,
            "courtconsideration_checkboxes_1", "citizenConsiderations", "Optional until web asks it on every draft: "
            + "absent stores null (never asked). Present, a non-empty list (or one string) of NonPublication, "
            + "DomesticAbuse, SeparatedOrEstranged, DeclarantRequirementsNotMet, Other and None, none twice, None only "
            + "alone. None stores the empty list; reasons are stored in that order, without None. Either route.");
        add(table,
            "courtconsideration_textarea_1", "citizenConsiderationDetails", "Required beside any reason: trimmed, 1 "
            + "to 1,000 characters with a CRLF or lone CR counted once. Refused, unless blank, beside None or "
            + "without the checkboxes answer. Either route.");
        add(table,
            "courtconsiderationdocuments_multiupload_1", NOT_STORED, "The answer's list is never read. The files "
            + "are the draft's own uploads under this field; never required, and submit queues them for the case as "
            + "'Evidence for a request to the court'. Accepted on any route.");
        add(table,
            "ajconsent_checkboxes_1", NOT_STORED, "Required: must hold the journey's declaration sentence. The "
            + "submission is the declaration, so no column is written.");
        add(table,
            "submittersemailaddress_email_1", "applicantEmail", "Required, trimmed, at most 256 characters, one "
            + "address. Also the address the confirmation email goes to.");
        add(table,
            "contacttelephonenumber_number_1", "applicantTelephone", "Required, trimmed, at most 50 characters.");
        add(table,
            "placeofbirth_select_1", NOT_STORED, "An input to the citizenship section, which is stored; the case "
            + "has no column for an adult's place of birth.");
        add(table,
            "dateofbirth_date_1", NOT_STORED, "An input to the citizenship section, which is stored; the case "
            + "has no column for an adult's date of birth (minorDateOfBirth is the minor's)." + ADULT_ONLY
            + " The minor's citizenship is derived from minorsdateofbirthandstatus_date_1.");
        add(table,
            "naturalisation_radios_1", NOT_STORED, CITIZENSHIP_INPUT);
        add(table,
            "parentstatusatbirth_radios_1", NOT_STORED, CITIZENSHIP_INPUT);
        add(table,
            "britishcitizen_radios_1", NOT_STORED, CITIZENSHIP_INPUT);
        add(table,
            "onbehalfofminordeclaration_checkboxes_1", NOT_STORED, "Required on the minor route: must hold the "
            + "sentence 'By ticking this box I/we hereby declare on behalf of the minor that I/we agree to the above "
            + "statements.', as one string or in a list. ajconsent_checkboxes_1 is required too. No column is "
            + "written." + MINOR_ONLY);
        return java.util.Collections.unmodifiableMap(table);
    }

    /** The minor route's answers (plan 20261214-citizen-minor-journey), before the nationality. */
    private static void addMinorRows(Map<String, Entry> table) {
        add(table,
            "parentsdetails_text_5", PARENT_NAME, "The forenames of the person with parental responsibility: "
            + "required" + NAME_PART + " That full name is the representative's name and the first of parents."
            + MINOR_ONLY);
        add(table,
            "parentsdetails_text_6", PARENT_NAME, "Their middle names: optional" + NAME_PART + MINOR_ONLY);
        add(table,
            "parentsdetails_text_4", PARENT_NAME, "Their surname: required" + NAME_PART + MINOR_ONLY);
        add(table,
            "parentsdetails_text_2", "parentRelationship", "Their relationship to the minor: required, trimmed, at "
            + "most 100 characters. Not printed on the deed." + MINOR_ONLY);
        add(table,
            "parentsdetails_address_1", "applicantAddress1, applicantAddress2, applicantTownCity, "
            + "applicantPostcode, representativeAddress1, representativeAddress2, representativeTownCity, "
            + "representativePostcode", "Required, by the applicant's address rule onto both the applicant "
            + "columns (correspondence and the deed's post) and the representative columns (the minor Gazette "
            + "sheet)." + MINOR_ONLY);
        add(table,
            "parentsdetails_radios_1", NOT_STORED, "Required: Yes or No, whether a second person has parental "
            + "responsibility. Yes requires the additional parent's answers; No refuses them." + MINOR_ONLY);
        add(table,
            "additionalparentdetails_text_1", SECOND_PARENT_NAME, "The second person's forenames: required on "
            + "Yes" + NAME_PART + " That full name is secondParentName and follows ' and ' in parents." + MINOR_ONLY);
        add(table,
            "additionalparentdetails_text_2", SECOND_PARENT_NAME, "Their middle names: optional" + NAME_PART
            + MINOR_ONLY);
        add(table,
            "additionalparentdetails_text_3", SECOND_PARENT_NAME, "Their surname: required on Yes" + NAME_PART
            + MINOR_ONLY);
        add(table,
            "additionalparentdetails_text_4", "secondParentRelationship", "Their relationship to the minor: "
            + "required on Yes, trimmed, at most 100 characters." + MINOR_ONLY);
        add(table,
            "minorsnewname_text_1", "newForename", REQUIRED_TRIMMED + MINOR_ONLY);
        add(table,
            "minorsnewname_text_2", "newMiddleName", "Optional, trimmed; blank is not stored." + MINOR_ONLY);
        add(table,
            "minorsnewname_text_3", "newSurname", REQUIRED_TRIMMED + MINOR_ONLY);
        add(table,
            "minorsoldname_text_1", "oldForename", REQUIRED_TRIMMED + MINOR_ONLY);
        add(table,
            "minorsoldname_text_2", "oldMiddleName", "Optional, trimmed; blank is not stored." + MINOR_ONLY);
        add(table,
            "minorsoldname_text_3", "oldSurname", REQUIRED_TRIMMED + MINOR_ONLY);
        add(table,
            "minorsmaritalstatus_radios_1", "maritalStatus", "Required: No becomes Single; Yes is refused (a "
            + "minor who is or has been married or in a civil partnership applies as an adult)." + MINOR_ONLY);
        add(table,
            "minorsdateofbirthandstatus_date_1", "minorDateOfBirth, ageOfMinor, ageOfMinorMonths", "Required: "
            + "day, month and year, each 1 to 4 digits, year at least 1000, a real date. The age on the day "
            + "received gives ageOfMinor (years) and ageOfMinorMonths (months past the last birthday); a date after "
            + "that day, or an age of 18 or more, is refused. Also the citizenship derivation's date." + MINOR_ONLY);
        add(table,
            "minorsconsentletter_multiupload_1", NOT_STORED, "The answer's list is never read. The files are the "
            + "draft's own uploads under this field; a minor aged 16 or 17 on the day received requires at least "
            + "one, and submit queues them for the case as 'Minors Consent Letter (16-17 years)'. Accepted on any "
            + "route.");
    }

    private static void add(Map<String, Entry> table, String field, String target, String rule) {
        table.put(field, new Entry(field, target, rule));
    }
}
