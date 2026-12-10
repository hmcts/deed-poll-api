package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.enums.DynamicsValues;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * The supplied visible columns, in their original order. No hidden source fields are mapped.
 *
 * <p>There is no applicant email column: the Gazette does not need it (ADR-0014). Stored option 27 stays a valid
 * {@code gazetteDetails} value, but no sheet has the column, so a tick for it is ignored.
 */
enum GazetteColumn {
    DISPLAY_REFERENCE(1, "Reference Number", "displayReference", DeedPoll::getDisplayReference, true),
    DATE_OF_APPLICATION(2, "Date of Application", "dateOfApplication", DeedPoll::getDateOfApplication, true),
    DATE_ENROLED(3, "Date Enroled", "dateEnroled", DeedPoll::getDateEnroled, true),
    TYPE(4, "Type", "type", DeedPoll::getType, true),
    NEW_FORENAME(5, "New Forename", "newForename", DeedPoll::getNewForename, true),
    NEW_MIDDLE_NAME(6, "New Middle Name", "newMiddleName", DeedPoll::getNewMiddleName, true),
    NEW_SURNAME(7, "New Surname", "newSurname", DeedPoll::getNewSurname, true),
    OLD_FORENAME(8, "Old Forename", "oldForename", DeedPoll::getOldForename, true),
    OLD_MIDDLE_NAME(9, "Old Middle Name", "oldMiddleName", DeedPoll::getOldMiddleName, true),
    OLD_SURNAME(10, "Old Surname", "oldSurname", DeedPoll::getOldSurname, true),
    MARITAL_STATUS(11, "Marital Status", "maritalStatus", DeedPoll::getMaritalStatus, false),
    NATIONALITY(12, "Nationality", "nationality", DeedPoll::getNationality, true),
    NATIONALITY_SECTION(13, "Section", "nationalitySection", DeedPoll::getNationalitySection, true),
    NATIONALITY_SECTION_OTHER(14, "Section Other", "nationalitySectionOther",
        DeedPoll::getNationalitySectionOther, true),
    APPLICANT_BUILDING_NO_NAME(15, "Applicant Building No/Name", "applicantBuildingNoName",
        DeedPoll::getApplicantBuildingNoName, false),
    APPLICANT_ADDRESS1(16, "Applicant Address 1", "applicantAddress1", DeedPoll::getApplicantAddress1, false),
    APPLICANT_ADDRESS2(17, "Applicant Address 2", "applicantAddress2", DeedPoll::getApplicantAddress2, false),
    APPLICANT_TOWN_CITY(18, "Applicant Town/City", "applicantTownCity", DeedPoll::getApplicantTownCity, false),
    APPLICANT_POSTCODE(19, "Applicant Postcode", "applicantPostcode", DeedPoll::getApplicantPostcode, false),
    REPRESENTATIVE_NAME(20, "Representative Name", "representativeName", DeedPoll::getRepresentativeName, true),
    REPRESENTATIVE_COMPANY(21, "Representative Company", "representativeCompany",
        DeedPoll::getRepresentativeCompany, true),
    REPRESENTATIVE_BUILDING_NO_NAME(22, "Representative Building No/Name", "representativeBuildingNoName",
        DeedPoll::getRepresentativeBuildingNoName, true),
    REPRESENTATIVE_ADDRESS1(23, "Representative Address 1", "representativeAddress1",
        DeedPoll::getRepresentativeAddress1, true),
    REPRESENTATIVE_ADDRESS2(24, "Representative Address 2", "representativeAddress2",
        DeedPoll::getRepresentativeAddress2, true),
    REPRESENTATIVE_TOWN_CITY(25, "Representative Town/City", "representativeTownCity",
        DeedPoll::getRepresentativeTownCity, true),
    REPRESENTATIVE_POSTCODE(26, "Representative Postcode", "representativePostcode",
        DeedPoll::getRepresentativePostcode, true);

    private final int code;
    private final String header;
    private final String field;
    private final Function<DeedPoll, Object> reader;
    private final boolean minor;

    GazetteColumn(int code, String header, String field, Function<DeedPoll, Object> reader, boolean minor) {
        this.code = code;
        this.header = header;
        this.field = field;
        this.reader = reader;
        this.minor = minor;
    }

    /**
     * The stored option number of this column in {@code gazetteDetails}; never renumbered.
     */
    int code() {
        return code;
    }

    /** The case field this column reads. */
    String field() {
        return field;
    }

    String header() {
        return header;
    }

    Object value(DeedPoll record) {
        Object value = reader.apply(record);
        if (value instanceof Enum<?> member) {
            String label = DynamicsValues.LABELS.get(field).get(member.name());
            if (label == null) {
                throw new IllegalStateException("Missing Gazette display label for " + field);
            }
            return label;
        }
        return value;
    }

    static List<GazetteColumn> columns(boolean adult) {
        return Arrays.stream(values()).filter(column -> adult || column.minor).toList();
    }
}
