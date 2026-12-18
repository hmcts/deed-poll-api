package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.ComputedFields;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollFields;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollWithComputed;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazettePublicationRule;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollState;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;
import uk.gov.hmcts.reform.deedpoll.entity.enums.MaritalStatus;
import uk.gov.hmcts.reform.deedpoll.entity.enums.GazettePublication;
import uk.gov.hmcts.reform.deedpoll.entity.enums.MasterDecision;
import uk.gov.hmcts.reform.deedpoll.entity.enums.Nationality;
import uk.gov.hmcts.reform.deedpoll.entity.enums.NationalitySection;
import uk.gov.hmcts.reform.deedpoll.entity.enums.PostCounter;
import uk.gov.hmcts.reform.deedpoll.entity.enums.Privacy;
import uk.gov.hmcts.reform.deedpoll.entity.enums.ReferToMaster;
import uk.gov.hmcts.reform.deedpoll.entity.enums.ReferralState;
import uk.gov.hmcts.reform.deedpoll.entity.enums.Urgency;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

/**
 * One case in full, with its notes, witnesses and documents.
 *
 * <p>This is the response for {@code GET /caseworker/cases/&#123;id&#125;}, and it is the whole case because
 * that is what the operation is for: the detail page derives its tabs, sections and rows from the same field
 * metadata the edit forms use, reading the record by field name, so a page rendering every tab needs every
 * field. Splitting it into four calls would also break the one query the reference deliberately does -- see
 * {@code DeedPollService.findDeedPoll}.
 *
 * <p><strong>The field set is {@link DeedPollFields}' readable names, exactly.</strong> Not the entity's
 * columns: {@code deedpoll_deedpoll} also carries {@code placeOfBirth} and the parent block, which belong to
 * the citizen application journey and are not on any caseworker form. The reference's own case schema does not
 * accept them either. A DTO that published them because they happened to be in the migration is precisely
 * what {@code package-info} means by never returning an entity, so
 * {@code CaseDetailResponseFieldsTest} asserts the two sets agree rather than leaving it to review.
 *
 * <p><strong>Enums are published as their member names</strong> ({@code "DeedOfRelinquishment"}), not as the
 * Dynamics option-set integers, because the member name is what the Postgres enum column stores and what
 * every ported rule matches on. The integers remain available through the enum's declaration order for a
 * consumer that needs to talk to Dynamics; nothing in this estate does.
 *
 * <p><strong>Dates are ISO-8601 local date-times with no offset</strong>, because the columns are
 * {@code timestamp(3)} without a time zone and inventing one on the way out would be a claim the data does not
 * make.
 *
 * <p>The mapping is written out one field at a time rather than derived by reflection from
 * {@link DeedPollFields}, for the reason that registry itself is written out: a field is published by being
 * listed. The hazard that buys -- a canonical constructor with eighty-one positional arguments, where two
 * transposed {@code String}s compile silently -- is covered by a test that populates every field with a
 * distinct value and compares the response against the record field by field.
 */
public record CaseDetailResponse(
    // --- Identity, allocated rather than submitted ---
    String id,
    Integer referencenumber,
    String displayReference,

    // --- General / classification ---
    DeedPollType type,
    DeedPollState state,
    Privacy privacy,
    Urgency urgency,
    String urgencyreason,
    PostCounter postCounter,
    Boolean inPerson,
    boolean migratedRecord,
    boolean retainPermanently,
    MaritalStatus maritalStatus,
    String feeReference,
    String onlineApplicationReference,

    // --- Applicant name ---
    String newForename,
    String newMiddleName,
    String newSurname,
    String oldForename,
    String oldMiddleName,
    String oldSurname,

    // --- Applicant address and contact ---
    String applicantBuildingNoName,
    String applicantEmail,
    String applicantTelephone,
    String applicantAddress1,
    String applicantAddress2,
    String applicantTownCity,
    String applicantPostcode,

    // --- Representative address and contact ---
    String representativeName,
    String representativeBuildingNoName,
    String representativeCompany,
    String representativeAddress1,
    String representativeEmail,
    String representativeAddress2,
    String representativeTelephone,
    String representativeTownCity,
    String representativePostcode,

    // --- Minor ---
    Integer ageOfMinor,
    Integer ageOfMinorMonths,
    LocalDateTime minorDateOfBirth,
    String parents,

    // --- Nationality ---
    Nationality nationality,
    NationalitySection nationalitySection,
    String nationalitySectionOther,

    // --- Declarations ---
    List<Integer> iShall,
    List<Integer> iHaveSubscribed,
    List<Integer> andAlsoMyOld,
    LocalDateTime dateOfDeclaration,

    // --- Dates driving state ---
    LocalDateTime dateOfApplication,
    LocalDateTime dateReceived,
    LocalDateTime awaitingFurtherDocsInfo,
    LocalDateTime signatureRequestedDate,
    LocalDateTime signatureReceivedDate,
    LocalDateTime dateReadyForMaster,
    LocalDateTime dateReferred,
    LocalDateTime dateEnroled,
    LocalDateTime dateReturned,
    LocalDateTime dateNoticeSentToLondonGazette,

    // --- Master / referral ---
    ReferToMaster referToMasterChoice,
    String masterName,
    String masterDirections,
    MasterDecision masterDecision,
    LocalDateTime masterDateOfDecision,
    LocalDateTime dateDecisionDirectionsReceived,
    String referralNotes,
    boolean publishToLondonGazette,

    // --- Gazette publication choice (V59) ---
    // What goes to the Gazette, derived from publishToLondonGazette and the stored customise flag, and the sheet
    // columns a Customise case publishes. The choice is writable, and the boolean beside it stays for today's admin.
    @Schema(description = "What goes to the Gazette for this case: Publish, DoNotPublish, or Customise (only the "
        + "ticked details). Derived from publishToLondonGazette, which stays for existing clients.")
    GazettePublication gazettePublication,
    @Schema(description = "The sheet columns a Customise case publishes, as option-set numbers; empty otherwise.")
    List<Integer> gazetteDetails,
    @Schema(description = "The case fields whose cells are blank on this case's Gazette sheet: the unticked details "
        + "of a Customise case, and for a transgender minor the old and new forenames and middle names. Computed by "
        + "the same rule the sheet uses; empty when nothing is withheld. It informs the reviewer and gates nothing.")
    List<String> gazetteWithheld,

    // --- Current referral state, denormalised ---
    // Not part of the ported block above: a read-model of the referral table, maintained by the referral
    // state machine, holding the state of the case's one live referral or null when it has none. Here
    // rather than only on the list row because the two case responses publish the same case, and a field
    // that appeared on a list and vanished on the detail read would be a field a client cannot rely on.
    ReferralState currentReferralState,

    // --- Awaiting the applicant's confirmation, denormalised ---
    // When the longest outstanding request for the applicant's confirmation was sent, or null when the case is
    // waiting for nothing. Beside the derived state and never inside it: a client shows "Returned -- awaiting
    // confirmation since 3 May" from the two fields together, because there is no ninth DeedPollState and
    // deliberately so (V16, V17). A date here where the list row carries a day count: the row answers "how
    // long", this answers "since when", and a date can be rendered in Welsh or compared by a client that wants
    // its own arithmetic.
    LocalDateTime awaitingConfirmationSince,

    // --- Publication direction, denormalised ---
    // True exactly when the case's latest directed live referral (Decided or Closed, greatest decisionDate) has
    // changesToStandardPublication = true: the Master directed changes to the standard Gazette publication.
    // A read-model of the referral table, recomputed on every referral write and never settable. It informs
    // the reviewer and gates nothing; it is not the case's publishToLondonGazette, which is a different fact.
    @Schema(description = "True when the case's latest directed live referral (Decided or Closed) asked for "
        + "changes to the standard Gazette publication. It reflects the referral, not the case's "
        + "publishToLondonGazette, and informs the reviewer without excluding or reordering any case.")
    boolean publicationChangesDirected,

    // --- What the citizen asked the court to consider (V69) ---
    // Written by citizen submit alone and never by staff (OnlineCaseFields). Null and empty are different answers.
    @ArraySchema(arraySchema = @Schema(nullable = true,
        description = "What the applicant asked the court to consider in their online application, as the names of "
            + "the referral reasons they ticked: null if they were never asked (a paper or staff-created case, or an "
            + "online application submitted before the question), empty if they answered that there is nothing to "
            + "consider. It decides nothing: no referral is raised from it. Staff cannot change it."),
        schema = @Schema(allowableValues = {"NonPublication", "DomesticAbuse", "SeparatedOrEstranged",
            "DeclarantRequirementsNotMet", "Other"}))
    List<String> citizenConsiderations,
    @Schema(nullable = true, description = "What the applicant told the court about the reasons in "
        + "citizenConsiderations, at most 1,000 characters; null unless a reason was ticked. Staff cannot change it.")
    String citizenConsiderationDetails,

    // --- Return / refund ---
    String returnReason,
    BigDecimal refundAmount,
    LocalDateTime dateOfRefund,
    String refundReference,

    // --- Audit ---
    LocalDateTime createdOn,
    LocalDateTime modifiedOn,
    String createdBy,
    String modifiedBy,

    // --- Derived, not stored ---
    Integer daysReceivedToEnroled,
    Integer daysReceivedToReturned,

    // --- Detail only: not on the saved response, because a write does not read the case's audit trail ---
    // When anything about the case last changed: modifiedOn, or the newest audited write to a child (a note, a
    // witness, a document, a referral, an email), whichever is later (repository/CaseLastChanged). Application
    // deletion sends it back as expectedLastChangedOn, and any change since refuses the deletion as stale.
    LocalDateTime lastChangedOn,

    // --- Detail only: the fields staff may not change on this case (OnlineCaseFields, ADR-0015) ---
    @ArraySchema(arraySchema = @Schema(requiredMode = Schema.RequiredMode.REQUIRED,
        description = "The case fields staff may not change on this case: \"feeReference\" for an online "
            + "application, whose Fee reference is its GOV.UK Pay payment ID, then always \"citizenConsiderations\" "
            + "and \"citizenConsiderationDetails\", the applicant's own answers. A PATCH that changes feeReference is "
            + "refused 400 on that field, and sending its current value is no change; a create or PATCH that names "
            + "either citizen answer at all is refused 400 on that field."))
    List<String> readOnlyFields,

    // --- Children, from the same read ---
    List<NoteResponse> notes,
    List<WitnessResponse> witnesses,
    List<DocumentResponse> documents) {

    /**
     * One case, its derived counts, when it last changed, the fields staff may not change on it and its three child
     * collections.
     *
     * <p>The collections must already be initialised: the domain fetches them inside its own transaction,
     * because {@code open-in-view} is off and there is no session left by the time a response is being built.
     */
    public static CaseDetailResponse from(DeedPollWithComputed found, LocalDateTime lastChangedOn,
                                          List<String> readOnlyFields) {
        DeedPoll record = found.deedPoll();
        ComputedFields computed = found.computed();

        return new CaseDetailResponse(
            record.getId(),
            record.getReferencenumber(),
            record.getDisplayReference(),

            record.getType(),
            record.getState(),
            record.getPrivacy(),
            record.getUrgency(),
            record.getUrgencyreason(),
            record.getPostCounter(),
            record.getInPerson(),
            record.isMigratedRecord(),
            record.isRetainPermanently(),
            record.getMaritalStatus(),
            record.getFeeReference(),
            record.getOnlineApplicationReference(),

            record.getNewForename(),
            record.getNewMiddleName(),
            record.getNewSurname(),
            record.getOldForename(),
            record.getOldMiddleName(),
            record.getOldSurname(),

            record.getApplicantBuildingNoName(),
            record.getApplicantEmail(),
            record.getApplicantTelephone(),
            record.getApplicantAddress1(),
            record.getApplicantAddress2(),
            record.getApplicantTownCity(),
            record.getApplicantPostcode(),

            record.getRepresentativeName(),
            record.getRepresentativeBuildingNoName(),
            record.getRepresentativeCompany(),
            record.getRepresentativeAddress1(),
            record.getRepresentativeEmail(),
            record.getRepresentativeAddress2(),
            record.getRepresentativeTelephone(),
            record.getRepresentativeTownCity(),
            record.getRepresentativePostcode(),

            record.getAgeOfMinor(),
            record.getAgeOfMinorMonths(),
            record.getMinorDateOfBirth(),
            record.getParents(),

            record.getNationality(),
            record.getNationalitySection(),
            record.getNationalitySectionOther(),

            integers(record.getIShall()),
            integers(record.getIHaveSubscribed()),
            integers(record.getAndAlsoMyOld()),
            record.getDateOfDeclaration(),

            record.getDateOfApplication(),
            record.getDateReceived(),
            record.getAwaitingFurtherDocsInfo(),
            record.getSignatureRequestedDate(),
            record.getSignatureReceivedDate(),
            record.getDateReadyForMaster(),
            record.getDateReferred(),
            record.getDateEnroled(),
            record.getDateReturned(),
            record.getDateNoticeSentToLondonGazette(),

            record.getReferToMasterChoice(),
            record.getMasterName(),
            record.getMasterDirections(),
            record.getMasterDecision(),
            record.getMasterDateOfDecision(),
            record.getDateDecisionDirectionsReceived(),
            record.getReferralNotes(),
            record.isPublishToLondonGazette(),
            GazettePublication.of(record.isPublishToLondonGazette(), record.isGazetteCustomised()),
            integers(record.getGazetteDetails()),
            GazettePublicationRule.withheldFields(record.getType(), record.isGazetteCustomised(),
                integers(record.getGazetteDetails())),

            record.getCurrentReferralState(),

            record.getAwaitingConfirmationSince(),

            record.isPublicationChangesDirected(),

            strings(record.getCitizenConsiderations()),
            record.getCitizenConsiderationDetails(),

            record.getReturnReason(),
            record.getRefundAmount(),
            record.getDateOfRefund(),
            record.getRefundReference(),

            record.getCreatedOn(),
            record.getModifiedOn(),
            record.getCreatedBy(),
            record.getModifiedBy(),

            computed.daysReceivedToEnroled(),
            computed.daysReceivedToReturned(),

            lastChangedOn,

            readOnlyFields,

            NoteResponse.from(record.getNotes()),
            WitnessResponse.from(record.getWitnesses()),
            DocumentResponse.from(record.getDocuments()));
    }

    /**
     * A multiselect column as a JSON array.
     *
     * <p>Null becomes an empty list rather than a JSON null, for the reason
     * {@code DocumentTypeResponse.integers} gives: the column is nullable only because a required Prisma list
     * produces a nullable column, and "nothing selected" is the same answer either way.
     */
    private static List<Integer> integers(Integer[] values) {
        return values == null ? List.of() : Arrays.asList(values);
    }

    /** A name-list column as a JSON array, keeping null as null: never asked is not the same as nothing ticked. */
    private static List<String> strings(String[] values) {
        return values == null ? null : List.of(values);
    }
}
