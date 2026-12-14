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
            "journeytype_radios_1", "type", "Adult becomes Adult. Minor is refused: the minor journey is not built.");
        add(table,
            "ajyourself_radios_1", NOT_STORED, "Required: changing my own name, a legal representative changing a "
            + "client's name, or completing the form on behalf of someone unable to; anything else is refused. The "
            + "two latter branches require the three 'Your details' answers, and changing one's own name refuses "
            + "them. No column records the branch.");
        add(table,
            "consentlettertolodgeonbehalfofanadult_multiupload_1", NOT_STORED, "The answer's list is never read. "
            + "The files are the draft's own uploads under this field; the on-behalf branch requires at least one, "
            + "and submit queues them for the case as 'Consent letter to lodge on behalf of an adult'.");
        add(table,
            "legalrepresentative_text_1", "representativeName", "Required on the legal-representative and "
            + "on-behalf branches, trimmed, at most 100 characters; refused on changing one's own name.");
        add(table,
            "legalrepresentative_email_1", "representativeEmail", "Required on the legal-representative and "
            + "on-behalf branches, trimmed, at most 256 characters, one address (the submitter's email rule); "
            + "refused on changing one's own name.");
        add(table,
            "legalrepresentative_address_1", "representativeAddress1, representativeAddress2, "
            + "representativeTownCity, representativePostcode", "Required on the legal-representative and "
            + "on-behalf branches, by the applicant's address rule onto the representative columns; refused on "
            + "changing one's own name.");
        add(table,
            "ajnewname_text_1", "newForename", REQUIRED_TRIMMED);
        add(table,
            "ajnewname_text_2", "newMiddleName", "Optional, trimmed; blank is not stored.");
        add(table,
            "ajnewname_text_3", "newSurname", REQUIRED_TRIMMED);
        add(table,
            "ajoldname_text_1", "oldForename", REQUIRED_TRIMMED);
        add(table,
            "ajoldname_text_2", "oldMiddleName", "Optional, trimmed; blank is not stored.");
        add(table,
            "ajoldname_text_3", "oldSurname", REQUIRED_TRIMMED);
        add(table,
            "applicantsaddress_address_1", "applicantAddress1, applicantAddress2, applicantTownCity, "
            + "applicantPostcode", "line one to applicantAddress1; line two, county and a country outside England, "
            + "Scotland, Wales, Northern Ireland and the UK joined with ', ' to applicantAddress2; city to "
            + "applicantTownCity; postcode to applicantPostcode. Line one, city, postcode and country are required.");
        add(table,
            "ajcurrentstatus_radios_1", "maritalStatus", "The four captured sentences become Single, "
            + "MarriedCivilPartnership, Widowed and DivorcedDissolved.");
        add(table,
            "ajnationality_radios_1", "nationality", "British citizen, British dependent territories citizen and "
            + "Commonwealth citizen become their members; 'None of these' becomes Unknown.");
        add(table,
            "ajuploadsupporting_multiupload_1", NOT_STORED, "The answer's list is never read. The files are the "
            + "draft's own uploads under this field; every branch requires at least one, and submit queues them for "
            + "the case as 'Other Supporting Document'.");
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
            + "has no column for an adult's date of birth (minorDateOfBirth is the minor's).");
        add(table,
            "naturalisation_radios_1", NOT_STORED, CITIZENSHIP_INPUT);
        add(table,
            "parentstatusatbirth_radios_1", NOT_STORED, CITIZENSHIP_INPUT);
        add(table,
            "britishcitizen_radios_1", NOT_STORED, CITIZENSHIP_INPUT);
        return java.util.Collections.unmodifiableMap(table);
    }

    private static void add(Map<String, Entry> table, String field, String target, String rule) {
        table.put(field, new Entry(field, target, rule));
    }
}
