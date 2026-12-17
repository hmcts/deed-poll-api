package uk.gov.hmcts.reform.deedpoll.domain.deedpoll;

import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollState;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;
import uk.gov.hmcts.reform.deedpoll.entity.enums.GazettePublication;
import uk.gov.hmcts.reform.deedpoll.entity.enums.MaritalStatus;
import uk.gov.hmcts.reform.deedpoll.entity.enums.MasterDecision;
import uk.gov.hmcts.reform.deedpoll.entity.enums.Nationality;
import uk.gov.hmcts.reform.deedpoll.entity.enums.NationalitySection;
import uk.gov.hmcts.reform.deedpoll.entity.enums.PostCounter;
import uk.gov.hmcts.reform.deedpoll.entity.enums.Privacy;
import uk.gov.hmcts.reform.deedpoll.entity.enums.ReferToMaster;
import uk.gov.hmcts.reform.deedpoll.entity.enums.Urgency;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Reading and writing a case's fields by the name the reference gives them.
 *
 * <p>The reference has no equivalent, and does not need one: TypeScript's spread operator merges a
 * patch into a record and its index signature reads any field by name. Java has neither, so the
 * name-to-accessor mapping has to be stated -- and stating it explicitly, rather than by reflection,
 * means a field only becomes writable by being listed here.
 *
 * <p><strong>{@link #WRITERS} is the reference's {@code createDeedPollSchema} field list.</strong> Only
 * the 67 fields it names are writable through a patch, so this registry is what makes
 * {@code referencenumber} and {@code displayReference} unsettable by a caller -- exactly what the
 * reference's "strips unknown keys" test asserts about the schema. The audit columns are unwritable
 * for the same reason, and the
 * public-journey fields ({@code placeOfBirth} and the parent block) are absent because the reference's
 * schema does not accept them either: they belong to the citizen journey, not to this API. Three of the parent
 * block ({@code parentRelationship}, {@code secondParentName}, {@code secondParentRelationship}) have writers and
 * no reader: citizen submit stores what a parent answered, and no write body can name them.
 *
 * <p>Every writer coerces. A patch may have come from the JSON schema (dates as ISO text, multiselects
 * as lists) or from a form body, and a column will not take one shape spelled as the other. Coercing at
 * the single point of write means neither producer has to know what the column is.
 */
public final class DeedPollFields {

    /** Every readable field name, mapped to the accessor that reads it off a case. */
    private static final Map<String, Function<DeedPoll, Object>> READERS = readers();

    /** Every writable field name, mapped to the setter that writes it, coercing on the way. */
    private static final Map<String, BiConsumer<DeedPoll, Object>> WRITERS = writers();

    /**
     * Readable fields no query or sort may name; see {@link #queryableFields}.
     */
    private static final Set<String> NOT_QUERYABLE = Set.of("gazettePublication", "gazetteDetails",
        OnlineCaseFields.CITIZEN_CONSIDERATIONS, OnlineCaseFields.CITIZEN_CONSIDERATION_DETAILS);

    private DeedPollFields() {
    }

    /** The names a patch may set, in the reference schema's declaration order. */
    public static Set<String> writableFields() {
        return WRITERS.keySet();
    }

    /**
     * Every stored field name -- the columns, and nothing derived.
     *
     * <p>Published for {@link CaseQuery}, which needs "is this a stored column" and must not ask
     * {@link #isWritable} instead: {@code referencenumber} and {@code state} are two of the most useful
     * things to query and neither is writable, so a queryability check built on the write registry would
     * refuse exactly the fields a caseworker reaches for first.
     *
     * <p>It is {@link #READERS} and not {@link FormFields#FIELD_BY_NAME} because the form has two fields
     * that are not columns -- the computed day counts, which {@link #displayValues} adds on top of
     * {@link #readAll}. A query names a column or it names nothing.
     */
    public static Set<String> readableFields() {
        return READERS.keySet();
    }

    /**
     * The fields a query or a sort may name: the stored ones, less the Gazette choice.
     *
     * <p>{@code gazettePublication} has no column to order or filter by, and {@code gazetteDetails} is a
     * working list for the sheet; the plan makes neither queryable, and the ready list stays
     * {@code publishToLondonGazette = true}, a column. The citizen's court-consideration answers are read on the
     * detail only (plan 20261217-citizen-court-consideration, decision 3), so neither is queryable or sortable.
     */
    public static Set<String> queryableFields() {
        Set<String> queryable = new LinkedHashSet<>(READERS.keySet());
        queryable.removeAll(NOT_QUERYABLE);
        return Collections.unmodifiableSet(queryable);
    }

    /** Whether a name is one a patch may set -- what "strips unknown keys" means here. */
    public static boolean isWritable(String field) {
        return WRITERS.containsKey(field);
    }

    /**
     * Writes one field onto a case, coercing the value to the column's type.
     *
     * @throws IllegalArgumentException if the name is not writable, which a caller reaching here has
     *     already had the chance to check with {@link #isWritable}
     */
    public static void write(DeedPoll record, String field, Object value) {
        BiConsumer<DeedPoll, Object> writer = WRITERS.get(field);
        if (writer == null) {
            throw new IllegalArgumentException("Not a writable DeedPoll field: " + field);
        }
        writer.accept(record, value);
    }

    /**
     * Every stored field of a case, by name.
     *
     * <p>This is the {@code ValidationInput} and gate input: a merged record read as a field map. The
     * child collections are deliberately absent -- reading them would trigger a lazy load for a caller
     * that only wants to know whether {@code parents} is populated.
     */
    public static Map<String, Object> readAll(DeedPoll record) {
        Map<String, Object> values = new LinkedHashMap<>();
        READERS.forEach((field, reader) -> values.put(field, reader.apply(record)));
        return values;
    }

    /**
     * {@link #readAll}, plus the fields citizen submit writes that no staff read shows yet, for the case audit only.
     *
     * <p>The audit records a value for every field a write set, read back from the saved case. The three parent-block
     * fields have writers and no reader (plan 20261214-citizen-minor-journey, decision 6), so without this their
     * values would be stored and never audited. They stay out of {@link #READERS}, which also feeds the detail page
     * and the queryable fields, until admin shows them.
     */
    public static Map<String, Object> auditValues(DeedPoll record) {
        Map<String, Object> values = readAll(record);
        values.put("parentRelationship", record.getParentRelationship());
        values.put("secondParentName", record.getSecondParentName());
        values.put("secondParentRelationship", record.getSecondParentRelationship());
        return values;
    }

    /**
     * Every field the detail and edit pages render: the stored ones, the derived day counts and the
     * three child collections.
     *
     * <p>Reading the collections DOES trigger their fetch, which is what a page showing them wants and
     * why this is separate from {@link #readAll}.
     */
    public static Map<String, Object> displayValues(DeedPollWithComputed withComputed) {
        DeedPoll record = withComputed.deedPoll();
        Map<String, Object> values = readAll(record);
        values.put("daysReceivedToEnroled", withComputed.computed().daysReceivedToEnroled());
        values.put("daysReceivedToReturned", withComputed.computed().daysReceivedToReturned());
        values.put("notes", record.getNotes());
        values.put("witnesses", record.getWitnesses());
        values.put("documents", record.getDocuments());
        return values;
    }

    /**
     * A patch value read as one of the domain types a rule needs, or null when it cannot be one.
     *
     * <p><strong>Why a reader of a patch has to coerce at all.</strong> {@link DeedPollPatch} places no type
     * constraint on its values, and legitimately so: a value may arrive as a domain type (the JSON schema
     * resolves an enum to its member) or as the text a caller sent ({@link FormPayload} yields a member name
     * for an enum field, because a form body has no types). {@link #WRITERS} coerces at the point of write,
     * which is why both producers work -- but the gates read the merged record BEFORE that write, so they
     * need the same coercion or a text-valued field reads as "not settled" and every rule depending on it
     * silently imposes nothing. That is the quiet half of the failure; the loud half is a cast.
     *
     * <p>Null for a value that is neither, rather than an exception. "Not a type this rule recognises" and
     * "no type" are the same thing to a gate, and a value that is genuinely wrong is refused by the schema
     * on the way in and by the writer on the way out -- both with better to say than a rule could.
     */
    public static <T> T asType(Class<T> type, Object value) {
        if (value == null) {
            return null;
        }
        if (type.isInstance(value)) {
            return type.cast(value);
        }
        if (!(value instanceof String text) || text.isEmpty()) {
            return null;
        }
        if (type == Boolean.class) {
            return "true".equals(text) || "false".equals(text) ? type.cast(Boolean.valueOf(text)) : null;
        }
        T[] members = type.getEnumConstants();
        if (members == null) {
            return null;
        }
        for (T member : members) {
            if (((Enum<?>) member).name().equals(text)) {
                return member;
            }
        }
        return null;
    }

    private static Map<String, Function<DeedPoll, Object>> readers() {
        Map<String, Function<DeedPoll, Object>> readers = new LinkedHashMap<>();

        // --- Identity, allocated rather than submitted ---
        readers.put("id", DeedPoll::getId);
        readers.put("referencenumber", DeedPoll::getReferencenumber);
        readers.put("displayReference", DeedPoll::getDisplayReference);

        // --- General / classification ---
        readers.put("type", DeedPoll::getType);
        readers.put("state", DeedPoll::getState);
        readers.put("privacy", DeedPoll::getPrivacy);
        readers.put("urgency", DeedPoll::getUrgency);
        readers.put("urgencyreason", DeedPoll::getUrgencyreason);
        readers.put("postCounter", DeedPoll::getPostCounter);
        readers.put("inPerson", DeedPoll::getInPerson);
        readers.put("migratedRecord", DeedPoll::isMigratedRecord);
        readers.put("retainPermanently", DeedPoll::isRetainPermanently);
        readers.put("maritalStatus", DeedPoll::getMaritalStatus);
        readers.put("feeReference", DeedPoll::getFeeReference);
        readers.put("onlineApplicationReference", DeedPoll::getOnlineApplicationReference);

        // --- Applicant name ---
        readers.put("newForename", DeedPoll::getNewForename);
        readers.put("newMiddleName", DeedPoll::getNewMiddleName);
        readers.put("newSurname", DeedPoll::getNewSurname);
        readers.put("oldForename", DeedPoll::getOldForename);
        readers.put("oldMiddleName", DeedPoll::getOldMiddleName);
        readers.put("oldSurname", DeedPoll::getOldSurname);

        // --- Applicant address and contact ---
        readers.put("applicantBuildingNoName", DeedPoll::getApplicantBuildingNoName);
        readers.put("applicantEmail", DeedPoll::getApplicantEmail);
        readers.put("applicantTelephone", DeedPoll::getApplicantTelephone);
        readers.put("applicantAddress1", DeedPoll::getApplicantAddress1);
        readers.put("applicantAddress2", DeedPoll::getApplicantAddress2);
        readers.put("applicantTownCity", DeedPoll::getApplicantTownCity);
        readers.put("applicantPostcode", DeedPoll::getApplicantPostcode);

        // --- Representative address and contact ---
        readers.put("representativeName", DeedPoll::getRepresentativeName);
        readers.put("representativeBuildingNoName", DeedPoll::getRepresentativeBuildingNoName);
        readers.put("representativeCompany", DeedPoll::getRepresentativeCompany);
        readers.put("representativeAddress1", DeedPoll::getRepresentativeAddress1);
        readers.put("representativeEmail", DeedPoll::getRepresentativeEmail);
        readers.put("representativeAddress2", DeedPoll::getRepresentativeAddress2);
        readers.put("representativeTelephone", DeedPoll::getRepresentativeTelephone);
        readers.put("representativeTownCity", DeedPoll::getRepresentativeTownCity);
        readers.put("representativePostcode", DeedPoll::getRepresentativePostcode);

        // --- Minor ---
        readers.put("ageOfMinor", DeedPoll::getAgeOfMinor);
        readers.put("ageOfMinorMonths", DeedPoll::getAgeOfMinorMonths);
        readers.put("minorDateOfBirth", DeedPoll::getMinorDateOfBirth);
        readers.put("parents", DeedPoll::getParents);

        // --- Nationality ---
        readers.put("nationality", DeedPoll::getNationality);
        readers.put("nationalitySection", DeedPoll::getNationalitySection);
        readers.put("nationalitySectionOther", DeedPoll::getNationalitySectionOther);

        // --- Declarations ---
        readers.put("iShall", DeedPoll::getIShall);
        readers.put("iHaveSubscribed", DeedPoll::getIHaveSubscribed);
        readers.put("andAlsoMyOld", DeedPoll::getAndAlsoMyOld);
        readers.put("dateOfDeclaration", DeedPoll::getDateOfDeclaration);

        // --- Dates driving state ---
        readers.put("dateOfApplication", DeedPoll::getDateOfApplication);
        readers.put("dateReceived", DeedPoll::getDateReceived);
        readers.put("awaitingFurtherDocsInfo", DeedPoll::getAwaitingFurtherDocsInfo);
        readers.put("signatureRequestedDate", DeedPoll::getSignatureRequestedDate);
        readers.put("signatureReceivedDate", DeedPoll::getSignatureReceivedDate);
        readers.put("dateReadyForMaster", DeedPoll::getDateReadyForMaster);
        readers.put("dateReferred", DeedPoll::getDateReferred);
        readers.put("dateEnroled", DeedPoll::getDateEnroled);
        readers.put("dateReturned", DeedPoll::getDateReturned);
        readers.put("dateNoticeSentToLondonGazette", DeedPoll::getDateNoticeSentToLondonGazette);

        // --- Master / referral ---
        readers.put("referToMasterChoice", DeedPoll::getReferToMasterChoice);
        readers.put("masterName", DeedPoll::getMasterName);
        readers.put("masterDirections", DeedPoll::getMasterDirections);
        readers.put("masterDecision", DeedPoll::getMasterDecision);
        readers.put("masterDateOfDecision", DeedPoll::getMasterDateOfDecision);
        readers.put("dateDecisionDirectionsReceived", DeedPoll::getDateDecisionDirectionsReceived);
        readers.put("referralNotes", DeedPoll::getReferralNotes);
        readers.put("publishToLondonGazette", DeedPoll::isPublishToLondonGazette);
        // Derived from two columns and written back to both. gazetteCustomised is deliberately not a field of its
        // own: the choice is one fact, and a second name for half of it could be patched to disagree with it.
        readers.put("gazettePublication", record -> GazettePublication.of(
            record.isPublishToLondonGazette(), record.isGazetteCustomised()));
        readers.put("gazetteDetails", DeedPoll::getGazetteDetails);

        // Readable but deliberately not writable, like state: it is a read-model of the referral table
        // maintained by the referral state machine, so a caller that could patch it could tell the case
        // list a case has a decided referral when it has none. Readable because it is a stored column
        // and the two case responses publish it, and because CaseQuery admits a name only if it is here.
        readers.put("currentReferralState", DeedPoll::getCurrentReferralState);

        // The other read-model of the referral table, and unwritable for the same reason: a caller who could
        // patch it could take a case out of the waiting list without anybody having answered, or put one in it
        // that was never asked. Readable because it is a stored column, because both case responses publish it,
        // and because CaseSort admits a name only if it is here -- it is the order the "awaiting confirmation"
        // tab is asked for. Not on a form tab and therefore not queryable: the tab is how it is asked about.
        readers.put("awaitingConfirmationSince", DeedPoll::getAwaitingConfirmationSince);

        // The third read-model of the referral table, unwritable for the same reason: a caller who could patch it
        // could tell the Gazette list a Master directed changes when none did. Readable because it is a stored
        // column and the case responses publish it. Not on a form tab, so not queryable.
        readers.put("publicationChangesDirected", DeedPoll::isPublicationChangesDirected);

        // --- What the citizen asked the court to consider (V69) ---
        // Readable, so staff see the answer and CASE_CREATED records it. Writable only so citizen submit's patch can
        // set them: DeedPollSchemas refuses a staff body naming either (OnlineCaseFields.CITIZEN_ANSWERS).
        readers.put(OnlineCaseFields.CITIZEN_CONSIDERATIONS, DeedPoll::getCitizenConsiderations);
        readers.put(OnlineCaseFields.CITIZEN_CONSIDERATION_DETAILS, DeedPoll::getCitizenConsiderationDetails);

        // --- Return / refund ---
        readers.put("returnReason", DeedPoll::getReturnReason);
        readers.put("refundAmount", DeedPoll::getRefundAmount);
        readers.put("dateOfRefund", DeedPoll::getDateOfRefund);
        readers.put("refundReference", DeedPoll::getRefundReference);

        // --- Audit ---
        readers.put("createdOn", DeedPoll::getCreatedOn);
        readers.put("modifiedOn", DeedPoll::getModifiedOn);
        readers.put("createdBy", DeedPoll::getCreatedBy);
        readers.put("modifiedBy", DeedPoll::getModifiedBy);

        return Collections.unmodifiableMap(readers);
    }

    private static Map<String, BiConsumer<DeedPoll, Object>> writers() {
        Map<String, BiConsumer<DeedPoll, Object>> writers = new LinkedHashMap<>();

        // --- General / classification ---
        writers.put("type", (e, v) -> e.setType(enumOf(DeedPollType.class, v)));
        writers.put("privacy", (e, v) -> e.setPrivacy(enumOf(Privacy.class, v)));
        writers.put("urgency", (e, v) -> e.setUrgency(enumOf(Urgency.class, v)));
        writers.put("urgencyreason", (e, v) -> e.setUrgencyreason(str(v)));
        writers.put("postCounter", (e, v) -> e.setPostCounter(enumOf(PostCounter.class, v)));
        writers.put("inPerson", (e, v) -> e.setInPerson(bool(v)));
        writers.put("migratedRecord", (e, v) -> e.setMigratedRecord(Boolean.TRUE.equals(bool(v))));
        writers.put("retainPermanently", (e, v) -> e.setRetainPermanently(Boolean.TRUE.equals(bool(v))));
        writers.put("maritalStatus", (e, v) -> e.setMaritalStatus(enumOf(MaritalStatus.class, v)));
        writers.put("feeReference", (e, v) -> e.setFeeReference(str(v)));
        writers.put("onlineApplicationReference", (e, v) -> e.setOnlineApplicationReference(str(v)));

        // --- Applicant name ---
        writers.put("newForename", (e, v) -> e.setNewForename(str(v)));
        writers.put("newMiddleName", (e, v) -> e.setNewMiddleName(str(v)));
        writers.put("newSurname", (e, v) -> e.setNewSurname(str(v)));
        writers.put("oldForename", (e, v) -> e.setOldForename(str(v)));
        writers.put("oldMiddleName", (e, v) -> e.setOldMiddleName(str(v)));
        writers.put("oldSurname", (e, v) -> e.setOldSurname(str(v)));

        // --- Applicant address and contact ---
        writers.put("applicantBuildingNoName", (e, v) -> e.setApplicantBuildingNoName(str(v)));
        writers.put("applicantEmail", (e, v) -> e.setApplicantEmail(str(v)));
        writers.put("applicantTelephone", (e, v) -> e.setApplicantTelephone(str(v)));
        writers.put("applicantAddress1", (e, v) -> e.setApplicantAddress1(str(v)));
        writers.put("applicantAddress2", (e, v) -> e.setApplicantAddress2(str(v)));
        writers.put("applicantTownCity", (e, v) -> e.setApplicantTownCity(str(v)));
        writers.put("applicantPostcode", (e, v) -> e.setApplicantPostcode(str(v)));

        // --- Representative address and contact ---
        writers.put("representativeName", (e, v) -> e.setRepresentativeName(str(v)));
        writers.put("representativeBuildingNoName", (e, v) -> e.setRepresentativeBuildingNoName(str(v)));
        writers.put("representativeCompany", (e, v) -> e.setRepresentativeCompany(str(v)));
        writers.put("representativeAddress1", (e, v) -> e.setRepresentativeAddress1(str(v)));
        writers.put("representativeEmail", (e, v) -> e.setRepresentativeEmail(str(v)));
        writers.put("representativeAddress2", (e, v) -> e.setRepresentativeAddress2(str(v)));
        writers.put("representativeTelephone", (e, v) -> e.setRepresentativeTelephone(str(v)));
        writers.put("representativeTownCity", (e, v) -> e.setRepresentativeTownCity(str(v)));
        writers.put("representativePostcode", (e, v) -> e.setRepresentativePostcode(str(v)));

        // --- Minor ---
        writers.put("ageOfMinor", (e, v) -> e.setAgeOfMinor(integer(v)));
        writers.put("ageOfMinorMonths", (e, v) -> e.setAgeOfMinorMonths(integer(v)));
        writers.put("minorDateOfBirth", (e, v) -> e.setMinorDateOfBirth(dateTime(v)));
        writers.put("parents", (e, v) -> e.setParents(str(v)));
        // Citizen submit's alone (plan 20261214-citizen-minor-journey, decision 6): no write body names them, because
        // DeedPollSchemas has no rule for them and strips them, and they are not readable until admin shows them, so
        // only CitizenApplicationMapper sets them on the patch it parses.
        writers.put("parentRelationship", (e, v) -> e.setParentRelationship(str(v)));
        writers.put("secondParentName", (e, v) -> e.setSecondParentName(str(v)));
        writers.put("secondParentRelationship", (e, v) -> e.setSecondParentRelationship(str(v)));

        // --- Nationality ---
        writers.put("nationality", (e, v) -> e.setNationality(enumOf(Nationality.class, v)));
        writers.put("nationalitySection", (e, v) -> e.setNationalitySection(enumOf(NationalitySection.class, v)));
        writers.put("nationalitySectionOther", (e, v) -> e.setNationalitySectionOther(str(v)));

        // --- Declarations ---
        writers.put("iShall", (e, v) -> e.setIShall(intArray(v)));
        writers.put("iHaveSubscribed", (e, v) -> e.setIHaveSubscribed(intArray(v)));
        writers.put("andAlsoMyOld", (e, v) -> e.setAndAlsoMyOld(intArray(v)));
        writers.put("dateOfDeclaration", (e, v) -> e.setDateOfDeclaration(dateTime(v)));

        // --- Dates driving state ---
        writers.put("dateOfApplication", (e, v) -> e.setDateOfApplication(dateTime(v)));
        writers.put("dateReceived", (e, v) -> e.setDateReceived(dateTime(v)));
        writers.put("awaitingFurtherDocsInfo", (e, v) -> e.setAwaitingFurtherDocsInfo(dateTime(v)));
        writers.put("signatureRequestedDate", (e, v) -> e.setSignatureRequestedDate(dateTime(v)));
        writers.put("signatureReceivedDate", (e, v) -> e.setSignatureReceivedDate(dateTime(v)));
        writers.put("dateReadyForMaster", (e, v) -> e.setDateReadyForMaster(dateTime(v)));
        writers.put("dateReferred", (e, v) -> e.setDateReferred(dateTime(v)));
        writers.put("dateEnroled", (e, v) -> e.setDateEnroled(dateTime(v)));
        writers.put("dateReturned", (e, v) -> e.setDateReturned(dateTime(v)));
        writers.put("dateNoticeSentToLondonGazette", (e, v) -> e.setDateNoticeSentToLondonGazette(dateTime(v)));

        // --- Master / referral ---
        writers.put("referToMasterChoice", (e, v) -> e.setReferToMasterChoice(enumOf(ReferToMaster.class, v)));
        writers.put("masterName", (e, v) -> e.setMasterName(str(v)));
        writers.put("masterDirections", (e, v) -> e.setMasterDirections(str(v)));
        writers.put("masterDecision", (e, v) -> e.setMasterDecision(enumOf(MasterDecision.class, v)));
        writers.put("masterDateOfDecision", (e, v) -> e.setMasterDateOfDecision(dateTime(v)));
        writers.put("dateDecisionDirectionsReceived", (e, v) -> e.setDateDecisionDirectionsReceived(dateTime(v)));
        writers.put("referralNotes", (e, v) -> e.setReferralNotes(str(v)));
        writers.put("publishToLondonGazette", (e, v) -> e.setPublishToLondonGazette(Boolean.TRUE.equals(bool(v))));
        writers.put("gazettePublication", (e, v) -> {
            GazettePublication choice = enumOf(GazettePublication.class, v);
            // Null is refused by the schema (the choice always has a value); a null reaching here changes nothing.
            if (choice != null) {
                e.setPublishToLondonGazette(choice.publishes());
                e.setGazetteCustomised(choice.customises());
            }
        });
        writers.put("gazetteDetails", (e, v) -> e.setGazetteDetails(intArray(v)));

        // Citizen submit's alone (plan 20261217-citizen-court-consideration, decision 3): DeedPollSchemas refuses a
        // staff body naming either, so only CitizenApplicationMapper sets them on the patch it parses.
        writers.put(OnlineCaseFields.CITIZEN_CONSIDERATIONS, (e, v) -> e.setCitizenConsiderations(stringArray(v)));
        writers.put(OnlineCaseFields.CITIZEN_CONSIDERATION_DETAILS,
            (e, v) -> e.setCitizenConsiderationDetails(str(v)));

        // --- Return / refund ---
        writers.put("returnReason", (e, v) -> e.setReturnReason(str(v)));
        writers.put("refundAmount", (e, v) -> e.setRefundAmount(decimal(v)));
        writers.put("dateOfRefund", (e, v) -> e.setDateOfRefund(dateTime(v)));
        writers.put("refundReference", (e, v) -> e.setRefundReference(str(v)));

        // Accepted only for seeding and import; normally derived from the populated dates, which is why
        // DeedPollService overwrites whatever a caller sent before the row is written.
        writers.put("state", (e, v) -> e.setState(enumOf(DeedPollState.class, v)));

        return Collections.unmodifiableMap(writers);
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Boolean bool(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean flag) {
            return flag;
        }
        return Boolean.valueOf(String.valueOf(value));
    }

    /**
     * A whole number, refusing what it cannot represent rather than coercing it.
     *
     * <p>{@code Number.intValue()} is deliberately not used. It truncates -- {@code 7.5} becomes {@code 7} --
     * and it narrows by wrapping -- {@code 4294967296} becomes {@code 0}. Those are the two failures
     * {@link DeedPollSchemas#integer} exists to prevent, and this is the last thing before the value is
     * persisted, so a silent coercion here produces exactly the wrong permanent answer that check was written
     * to stop: an {@code ageOfMinor} of 7 on a case whose caller said 7.5.
     *
     * <p>Refusing rather than truncating matters even though the JSON path is already guarded, because
     * {@link DeedPollSchemas} is not the only producer of a patch. {@link FormPayload#readNumber} falls back to
     * a {@code BigDecimal} for a numeric field, so a form submitting {@code 7.5} reaches here as a
     * {@code BigDecimal} with nothing in between to reject it.
     */
    private static Integer integer(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Integer number) {
            return number;
        }
        if (value instanceof BigDecimal number) {
            // Exact: raises ArithmeticException for a fraction or an out-of-range value rather than silently
            // dropping either.
            return number.intValueExact();
        }
        if (value instanceof Number number) {
            BigDecimal exact = new BigDecimal(number.toString());
            return exact.intValueExact();
        }
        return Integer.valueOf(String.valueOf(value).trim());
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal amount) {
            return amount;
        }
        if (value instanceof Number number) {
            return new BigDecimal(number.toString());
        }
        return new BigDecimal(String.valueOf(value).trim());
    }

    private static LocalDateTime dateTime(Object value) {
        return Dates.toDateTime(value);
    }

    /**
     * A multiselect value as the {@code integer[]} column takes it.
     *
     * <p>Null becomes an empty array rather than null. The column is nullable, but the reference
     * defaults it to {@code []} and the schema refuses a null for it, so a null arriving here is a
     * caller mistake that an empty selection represents honestly.
     */
    private static Integer[] intArray(Object value) {
        if (value == null) {
            return new Integer[0];
        }
        if (value instanceof Integer[] array) {
            return array;
        }
        if (value instanceof Collection<?> || value instanceof Object[]) {
            List<Integer> numbers = FormValues.toIntList(value);
            return numbers.toArray(new Integer[0]);
        }
        return new Integer[] {integer(value)};
    }

    /**
     * A list of names as a {@code varchar[]} column takes it. Null stays null, unlike {@link #intArray}: for the
     * citizen's considerations null (never asked) and empty (nothing to consider) are different answers.
     */
    private static String[] stringArray(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String[] array) {
            return array;
        }
        if (value instanceof Collection<?> values) {
            return values.stream().map(String::valueOf).toArray(String[]::new);
        }
        if (value instanceof Object[] values) {
            return Arrays.stream(values).map(String::valueOf).toArray(String[]::new);
        }
        return new String[] {String.valueOf(value)};
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, Object value) {
        if (value == null) {
            return null;
        }
        if (type.isInstance(value)) {
            return type.cast(value);
        }
        return Enum.valueOf(type, String.valueOf(value));
    }
}
