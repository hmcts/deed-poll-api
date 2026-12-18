package uk.gov.hmcts.reform.deedpoll.domain.staging;

import java.util.Arrays;
import java.util.Optional;

/**
 * The four journey upload pages a citizen's file can come from, and the document type each becomes on the case. This
 * is the one statement of that mapping (plan 20261214-citizen-5a, decisions 2 and 9; plan
 * 20261214-citizen-minor-journey, decision 7; plan 20261217-citizen-court-consideration, decision 5); V69's CHECK holds
 * the same four names.
 */
public enum EvidenceField {
    /** "Other Supporting Document", seeded by V39. */
    SUPPORTING_DOCUMENTS("ajuploadsupporting_multiupload_1", "ef440e46-1d5f-5f3e-9c3e-604a2eeee6c8"),
    /** "Consent letter to lodge on behalf of an adult", seeded by V66. */
    CONSENT_LETTER("consentlettertolodgeonbehalfofanadult_multiupload_1", "6f0d2c1e-4b8a-5e37-9a51-3c2d7e8f9b40"),
    /** "Minors Consent Letter (16-17 years)", seeded by V47: the Power App's type for these letters. */
    MINOR_CONSENT_LETTER("minorsconsentletter_multiupload_1", "84a9c547-5ea7-5413-b032-fca38c2113ba"),
    /** "Evidence for a request to the court", seeded by V69. Never required. */
    COURT_CONSIDERATION("courtconsiderationdocuments_multiupload_1", "052f5cf9-2a97-50d6-b868-26956c12dfdf");

    private final String wireName;
    private final String documentTypeId;

    EvidenceField(String wireName, String documentTypeId) {
        this.wireName = wireName;
        this.documentTypeId = documentTypeId;
    }

    /**
     * The journey's field name, as stored in the stage's {@code field} column and sent by web.
     */
    public String wireName() {
        return wireName;
    }

    public String documentTypeId() {
        return documentTypeId;
    }

    public static Optional<EvidenceField> of(String wireName) {
        return Arrays.stream(values()).filter(field -> field.wireName.equals(wireName)).findFirst();
    }
}
