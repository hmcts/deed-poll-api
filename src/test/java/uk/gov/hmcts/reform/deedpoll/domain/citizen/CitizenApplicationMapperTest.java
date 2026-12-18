package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollPatch;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollValidation;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.ValidationInput;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;
import uk.gov.hmcts.reform.deedpoll.entity.enums.MaritalStatus;
import uk.gov.hmcts.reform.deedpoll.entity.enums.Nationality;
import uk.gov.hmcts.reform.deedpoll.entity.enums.NationalitySection;
import uk.gov.hmcts.reform.deedpoll.entity.enums.PostCounter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.Period;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CitizenApplicationMapperTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final LocalDate RECEIVED = LocalDate.of(2026, 12, 7);

    private static ObjectNode answers() {
        ObjectNode node = JSON.createObjectNode();
        node.put("journeytype_radios_1", "Adult");
        node.put("ajyourself_radios_1", CitizenApplicationMapper.OWN_NAME);
        node.put("ajnewname_text_1", "  Alexandra ");
        node.put("ajnewname_text_2", "Jane");
        node.put("ajnewname_text_3", "Okonkwo");
        node.put("ajoldname_text_1", "Alexander");
        node.put("ajoldname_text_3", "Smith");
        ObjectNode address = node.putObject("applicantsaddress_address_1");
        address.put("address_line_one", "12 Cedar Road");
        address.put("address_line_two", "Flat 4");
        address.put("city", "Leeds");
        address.put("county", "West Yorkshire");
        address.put("postcode", "LS1 4AB");
        address.put("country", "England");
        node.put("ajcurrentstatus_radios_1", "Married/civil partnership");
        node.put("ajnationality_radios_1", "British citizen");
        node.putArray("ajconsent_checkboxes_1").add(CitizenApplicationMapper.DECLARATION);
        node.put("submittersemailaddress_email_1", " a.okonkwo@example.com ");
        node.put("contacttelephonenumber_number_1", "+44 7700 900123");
        node.put("placeofbirth_select_1", "England");
        node.putObject("dateofbirth_date_1").put("day", "1").put("month", "2").put("year", "1990");
        node.put("naturalisation_radios_1", "No");
        node.putArray("ajuploadsupporting_multiupload_1");
        return node;
    }

    private static JsonNode citizenship(String section) {
        return JSON.createObjectNode().put("section", section).put("provenance", "derived");
    }

    private static List<String> refusedFields(JsonNode answers, JsonNode citizenship) {
        try {
            CitizenApplicationMapper.toPatch(answers, citizenship, RECEIVED);
        } catch (InvalidInputError refused) {
            return refused.errors().stream().map(FieldError::field).toList();
        }
        throw new AssertionError("expected a refusal");
    }

    @Test
    void mapsEveryField() {
        DeedPollPatch patch = CitizenApplicationMapper.toPatch(answers(), citizenship("Section 1 (1)"), RECEIVED);

        assertThat(patch.get("type")).isEqualTo(DeedPollType.Adult);
        assertThat(patch.get("postCounter")).isEqualTo(PostCounter.Online);
        assertThat(patch.get("inPerson")).isEqualTo(false);
        assertThat(patch.get("newForename")).isEqualTo("Alexandra");
        assertThat(patch.get("newMiddleName")).isEqualTo("Jane");
        assertThat(patch.get("newSurname")).isEqualTo("Okonkwo");
        assertThat(patch.get("oldForename")).isEqualTo("Alexander");
        assertThat(patch.has("oldMiddleName")).isFalse();
        assertThat(patch.get("oldSurname")).isEqualTo("Smith");
        assertThat(patch.get("applicantAddress1")).isEqualTo("12 Cedar Road");
        assertThat(patch.get("applicantAddress2")).isEqualTo("Flat 4, West Yorkshire");
        assertThat(patch.get("applicantTownCity")).isEqualTo("Leeds");
        assertThat(patch.get("applicantPostcode")).isEqualTo("LS1 4AB");
        assertThat(patch.get("maritalStatus")).isEqualTo(MaritalStatus.MarriedCivilPartnership);
        assertThat(patch.get("nationality")).isEqualTo(Nationality.BritishCitizen);
        assertThat(patch.get("nationalitySection")).isEqualTo(NationalitySection.Section1);
        assertThat(patch.get("applicantEmail")).isEqualTo("a.okonkwo@example.com");
        assertThat(patch.get("applicantTelephone")).isEqualTo("+44 7700 900123");
        assertThat(patch.dateOf("dateReceived")).isEqualTo(RECEIVED.atStartOfDay());
    }

    @Test
    void mapsEachChoice() {
        for (var status : java.util.Map.of(
            "Single, never married and never registered in a civil partnership", MaritalStatus.Single,
            "Widowed", MaritalStatus.Widowed,
            "Divorced/civil partnership dissolved", MaritalStatus.DivorcedDissolved).entrySet()) {
            ObjectNode a = answers();
            a.put("ajcurrentstatus_radios_1", status.getKey());
            assertThat(CitizenApplicationMapper.toPatch(a, null, RECEIVED).get("maritalStatus"))
                .isEqualTo(status.getValue());
        }
        for (var nat : java.util.Map.of(
            "British dependent territories citizen", Nationality.BritishDependantTerritoriesCitizen,
            "Commonwealth citizen", Nationality.CommonwealthCitizen,
            "None of these", Nationality.Unknown).entrySet()) {
            ObjectNode a = answers();
            a.put("ajnationality_radios_1", nat.getKey());
            assertThat(CitizenApplicationMapper.toPatch(a, null, RECEIVED).get("nationality"))
                .isEqualTo(nat.getValue());
        }
        for (var section : java.util.Map.of(
            "Section 11 (1)", NationalitySection.Section11,
            "Section 37 (1)", NationalitySection.Section37,
            "Section 6 (1)", NationalitySection.Section6).entrySet()) {
            assertThat(CitizenApplicationMapper.toPatch(answers(), citizenship(section.getKey()), RECEIVED)
                .get("nationalitySection")).isEqualTo(section.getValue());
        }
    }

    @Test
    void noSectionIsUnknown() {
        assertThat(CitizenApplicationMapper.toPatch(answers(), null, RECEIVED).get("nationalitySection"))
            .isEqualTo(NationalitySection.Unknown);
        assertThat(CitizenApplicationMapper.toPatch(answers(), JSON.createObjectNode(), RECEIVED)
            .get("nationalitySection")).isEqualTo(NationalitySection.Unknown);
    }

    @Test
    void anOverseasCountryIsKeptAndAHomeNationIsNot() {
        ObjectNode a = answers();
        ObjectNode address = (ObjectNode) a.get("applicantsaddress_address_1");
        address.put("country", "France");
        address.put("address_line_two", "");
        address.put("county", "");
        assertThat(CitizenApplicationMapper.toPatch(a, null, RECEIVED).get("applicantAddress2")).isEqualTo("France");
        address.put("country", "United Kingdom");
        assertThat(CitizenApplicationMapper.toPatch(a, null, RECEIVED).has("applicantAddress2")).isFalse();
    }

    @Test
    void refusesEachMissingRequiredAnswerByFieldName() {
        for (String field : List.of("journeytype_radios_1", "ajyourself_radios_1", "ajnewname_text_1",
            "ajnewname_text_3", "ajoldname_text_1", "ajoldname_text_3", "applicantsaddress_address_1",
            "ajcurrentstatus_radios_1", "ajnationality_radios_1", "ajconsent_checkboxes_1",
            "submittersemailaddress_email_1", "contacttelephonenumber_number_1")) {
            ObjectNode a = answers();
            a.remove(field);
            assertThat(refusedFields(a, null)).as(field).containsExactly(field);
        }
    }

    @Test
    void refusesAnIncompleteAddressAndAnOverlongPart() {
        ObjectNode a = answers();
        ((ObjectNode) a.get("applicantsaddress_address_1")).remove("postcode");
        assertThat(refusedFields(a, null)).containsExactly("applicantsaddress_address_1");
        ObjectNode b = answers();
        ((ObjectNode) b.get("applicantsaddress_address_1")).put("city", "x".repeat(101));
        assertThat(refusedFields(b, null)).containsExactly("applicantsaddress_address_1");
    }

    @Test
    void refusesUnsupportedBranchesAndUnknownChoices() {
        ObjectNode unknown = answers();
        unknown.put("journeytype_radios_1", "MinorTransgender");
        assertThat(refusedFields(unknown, null)).containsExactly("journeytype_radios_1");
        ObjectNode other = answers();
        other.put("ajyourself_radios_1", "No, I am somebody else");
        assertThat(refusedFields(other, null)).containsExactly("ajyourself_radios_1");
        ObjectNode status = answers();
        status.put("ajcurrentstatus_radios_1", "Engaged");
        assertThat(refusedFields(status, null)).containsExactly("ajcurrentstatus_radios_1");
        assertThat(refusedFields(answers(), citizenship("Section 99"))).containsExactly("citizenship.section");
    }

    private static ObjectNode representedAnswers(String branch) {
        ObjectNode node = answers();
        node.put("ajyourself_radios_1", branch);
        node.put("legalrepresentative_text_1", " Priya Shah ");
        node.put("legalrepresentative_email_1", " p.shah@example.com ");
        ObjectNode address = node.putObject("legalrepresentative_address_1");
        address.put("address_line_one", "1 Chambers Lane");
        address.put("address_line_two", "Floor 2");
        address.put("city", "London");
        address.put("county", "");
        address.put("postcode", "EC4A 1AA");
        address.put("country", "Ireland");
        return node;
    }

    private static final List<String> REPRESENTED = List.of(
        CitizenApplicationMapper.LEGAL_REPRESENTATIVE, CitizenApplicationMapper.ON_BEHALF);

    @Test
    void mapsBothRepresentedBranchesToTheRepresentativeColumnsAndLeavesTheApplicantAlone() {
        DeedPollPatch own = CitizenApplicationMapper.toPatch(answers(), null, RECEIVED);
        for (String branch : REPRESENTED) {
            ObjectNode a = representedAnswers(branch);
            a.putArray("consentlettertolodgeonbehalfofanadult_multiupload_1").add("letter.pdf");
            DeedPollPatch patch = CitizenApplicationMapper.toPatch(a, null, RECEIVED);

            assertThat(patch.get("representativeName")).isEqualTo("Priya Shah");
            assertThat(patch.get("representativeEmail")).isEqualTo("p.shah@example.com");
            assertThat(patch.get("representativeAddress1")).isEqualTo("1 Chambers Lane");
            assertThat(patch.get("representativeAddress2")).isEqualTo("Floor 2, Ireland");
            assertThat(patch.get("representativeTownCity")).isEqualTo("London");
            assertThat(patch.get("representativePostcode")).isEqualTo("EC4A 1AA");
            for (String column : List.of("newForename", "oldSurname", "applicantAddress1", "applicantAddress2",
                "applicantTownCity", "applicantPostcode", "applicantEmail", "applicantTelephone", "maritalStatus",
                "nationality", "type")) {
                assertThat(patch.get(column)).as(column).isEqualTo(own.get(column));
            }
            assertThat(patch.has("representativeTelephone")).isFalse();
            assertThat(patch.has("representativeCompany")).isFalse();
        }
    }

    @Test
    void theOwnNameBranchWritesNoRepresentativeColumn() {
        DeedPollPatch patch = CitizenApplicationMapper.toPatch(answers(), null, RECEIVED);
        for (String column : List.of("representativeName", "representativeEmail", "representativeAddress1",
            "representativeAddress2", "representativeTownCity", "representativePostcode")) {
            assertThat(patch.has(column)).as(column).isFalse();
        }
    }

    @Test
    void refusesEachMissingYourDetailsAnswerOnBothRepresentedBranches() {
        for (String branch : REPRESENTED) {
            for (String field : List.of("legalrepresentative_text_1", "legalrepresentative_email_1",
                "legalrepresentative_address_1")) {
                ObjectNode a = representedAnswers(branch);
                a.remove(field);
                assertThat(refusedFields(a, null)).as(field).containsExactly(field);
                ObjectNode blank = representedAnswers(branch);
                blank.put(field, " ");
                assertThat(refusedFields(blank, null)).as(field + " blank").containsExactly(field);
            }
        }
    }

    @Test
    void refusesAnOverlongOrMalformedYourDetailsAnswer() {
        for (String branch : REPRESENTED) {
            ObjectNode name = representedAnswers(branch);
            name.put("legalrepresentative_text_1", "x".repeat(101));
            assertThat(refusedFields(name, null)).containsExactly("legalrepresentative_text_1");
            ObjectNode longestName = representedAnswers(branch);
            longestName.put("legalrepresentative_text_1", "x".repeat(100));
            assertThat(CitizenApplicationMapper.toPatch(longestName, null, RECEIVED).get("representativeName"))
                .isEqualTo("x".repeat(100));
            for (String email : List.of("not-an-email", "a@b", "a@b.com, c@d.com",
                "a@" + "x".repeat(260) + ".com")) {
                ObjectNode a = representedAnswers(branch);
                a.put("legalrepresentative_email_1", email);
                assertThat(refusedFields(a, null)).as("length " + email.length())
                    .containsExactly("legalrepresentative_email_1");
            }
            ObjectNode city = representedAnswers(branch);
            ((ObjectNode) city.get("legalrepresentative_address_1")).put("city", "x".repeat(101));
            assertThat(refusedFields(city, null)).containsExactly("legalrepresentative_address_1");
            ObjectNode postcode = representedAnswers(branch);
            ((ObjectNode) postcode.get("legalrepresentative_address_1")).put("postcode", "x".repeat(11));
            assertThat(refusedFields(postcode, null)).containsExactly("legalrepresentative_address_1");
            ObjectNode incomplete = representedAnswers(branch);
            ((ObjectNode) incomplete.get("legalrepresentative_address_1")).remove("country");
            assertThat(refusedFields(incomplete, null)).containsExactly("legalrepresentative_address_1");
        }
    }

    @Test
    void refusesARepresentativeAnswerOnAnOwnNameDraft() {
        ObjectNode represented = representedAnswers(CitizenApplicationMapper.LEGAL_REPRESENTATIVE);
        for (String field : List.of("legalrepresentative_text_1", "legalrepresentative_email_1",
            "legalrepresentative_address_1")) {
            ObjectNode a = answers();
            a.set(field, represented.get(field));
            assertThat(refusedFields(a, null)).as(field).containsExactly(field);
        }
    }

    @Test
    void theConsentLetterIsAcceptedOnAnyBranchAndStoresNothing() {
        ObjectNode a = answers();
        a.putArray("consentlettertolodgeonbehalfofanadult_multiupload_1").add("letter.pdf");
        DeedPollPatch withLetter = CitizenApplicationMapper.toPatch(a, null, RECEIVED);
        DeedPollPatch without = CitizenApplicationMapper.toPatch(answers(), null, RECEIVED);
        assertThat(withLetter.values()).isEqualTo(without.values());
        assertThat(CitizenAnswerMapping.entries().get("consentlettertolodgeonbehalfofanadult_multiupload_1")
            .stored()).isFalse();
    }

    @Test
    void representativeColumnsAreReportedUnderTheirJourneyField() {
        Map<String, String> expected = Map.of(
            "representativeName", "legalrepresentative_text_1",
            "representativeEmail", "legalrepresentative_email_1",
            "representativeAddress1", "legalrepresentative_address_1",
            "representativeAddress2", "legalrepresentative_address_1",
            "representativeTownCity", "legalrepresentative_address_1",
            "representativePostcode", "legalrepresentative_address_1");
        expected.forEach((column, field) ->
            assertThat(CitizenApplicationMapper.journeyField(column, DeedPollType.Adult)).as(column).isEqualTo(field));
    }

    @Test
    void refusesAnUnknownAnswerKeyAndABadDeclaration() {
        ObjectNode a = answers();
        a.put("ajnationalityact_radios_1", "Section 1 (1)");
        assertThat(refusedFields(a, null)).containsExactly("answers.ajnationalityact_radios_1");
        ObjectNode b = answers();
        b.putArray("ajconsent_checkboxes_1").add("agreed");
        assertThat(refusedFields(b, null)).containsExactly("ajconsent_checkboxes_1");
    }

    @Test
    void acceptsTheDeclarationAsTheSingleStringAOneBoxCheckboxPosts() {
        ObjectNode a = answers();
        a.put("ajconsent_checkboxes_1", CitizenApplicationMapper.DECLARATION);

        DeedPollPatch patch = CitizenApplicationMapper.toPatch(a, citizenship("Section 1 (1)"), RECEIVED);

        assertThat(patch.get("type")).isEqualTo(DeedPollType.Adult);
    }

    @Test
    void refusesADeclarationThatIsNotTheSentenceInEitherShape() {
        List<JsonNode> refusals = List.of(
            JSON.getNodeFactory().textNode("agreed"),
            JSON.getNodeFactory().textNode(""),
            JSON.getNodeFactory().textNode(CitizenApplicationMapper.DECLARATION + " "),
            JSON.getNodeFactory().booleanNode(true),
            JSON.createArrayNode(),
            JSON.createObjectNode().put("0", CitizenApplicationMapper.DECLARATION));
        for (JsonNode refusal : refusals) {
            ObjectNode a = answers();
            a.set("ajconsent_checkboxes_1", refusal);
            assertThat(refusedFields(a, null)).as(refusal.toString()).containsExactly("ajconsent_checkboxes_1");
        }
    }

    @Test
    void refusesABadEmailTelephoneAndName() {
        List<String> badEmails = List.of(
            "not-an-email", "a@b", "a@b.com, c@d.com", "a b@c.com", "a@" + "x".repeat(260) + ".com");
        for (String email : badEmails) {
            ObjectNode a = answers();
            a.put("submittersemailaddress_email_1", email);
            assertThat(refusedFields(a, null)).as("length " + email.length())
                .containsExactly("submittersemailaddress_email_1");
        }
        ObjectNode phone = answers();
        phone.put("contacttelephonenumber_number_1", "1".repeat(51));
        assertThat(refusedFields(phone, null)).containsExactly("contacttelephonenumber_number_1");
        ObjectNode name = answers();
        name.put("ajnewname_text_1", "x".repeat(1001));
        assertThat(refusedFields(name, null)).containsExactly("ajnewname_text_1");
    }

    @Test
    void refusesNoAnswersAtAll() {
        assertThat(refusedFields(null, null)).containsExactly("answers");
        assertThat(refusedFields(JSON.createArrayNode(), null)).containsExactly("answers");
    }

    @Test
    void noValueReachesARefusal() {
        ObjectNode a = answers();
        a.put("ajnewname_text_1", "x".repeat(1001));
        a.put("submittersemailaddress_email_1", "secret.person@example.com extra");
        a.put("ajcurrentstatus_radios_1", "Secret status");
        a.put("zzsecret_text_1", "Secret value");
        assertThatThrownBy(() -> CitizenApplicationMapper.toPatch(a, citizenship("Secret section"), RECEIVED))
            .isInstanceOfSatisfying(InvalidInputError.class, refused -> {
                List<String> text = new ArrayList<>();
                text.add(refused.getMessage());
                refused.errors().forEach(error -> text.add(error.field() + " " + error.message()));
                String all = String.join("\n", text).toLowerCase(java.util.Locale.ROOT);
                assertThat(all).doesNotContain("secret.person", "secret status", "secret value", "secret section",
                    "xxxxxxxxxx");
            });
    }

    @Test
    void correspondenceEmailIsTheTrimmedAddressOrNothing() {
        assertThat(CitizenApplicationMapper.correspondenceEmail(answers())).contains("a.okonkwo@example.com");
        ObjectNode a = answers();
        a.put("submittersemailaddress_email_1", "nope");
        assertThat(CitizenApplicationMapper.correspondenceEmail(a)).isEmpty();
        assertThat(CitizenApplicationMapper.correspondenceEmail(null)).isEmpty();
        a.remove("submittersemailaddress_email_1");
        assertThat(CitizenApplicationMapper.correspondenceEmail(a)).isEmpty();
    }

    // --- The minor route (plan 20261214-citizen-minor-journey) ---

    private static final LocalDate AGED_TEN = LocalDate.of(2016, 5, 20);

    private static ObjectNode minorAnswers(LocalDate dateOfBirth) {
        ObjectNode node = JSON.createObjectNode();
        node.put("journeytype_radios_1", "Minor");
        node.put("parentsdetails_text_5", " Jane ");
        node.put("parentsdetails_text_6", "Mary");
        node.put("parentsdetails_text_4", "Smith");
        node.put("parentsdetails_text_2", " Mother ");
        ObjectNode address = node.putObject("parentsdetails_address_1");
        address.put("address_line_one", "3 Elm Street");
        address.put("address_line_two", "");
        address.put("city", "York");
        address.put("county", "North Yorkshire");
        address.put("postcode", "YO1 7HH");
        address.put("country", "England");
        node.put("parentsdetails_radios_1", "No");
        node.put("minorsnewname_text_1", " Sam ");
        node.put("minorsnewname_text_3", "Smith");
        node.put("minorsoldname_text_1", "Samuel");
        node.put("minorsoldname_text_2", "Lee");
        node.put("minorsoldname_text_3", "Brown");
        node.put("minorsmaritalstatus_radios_1", "No");
        setDate(node, dateOfBirth);
        node.put("ajnationality_radios_1", "British citizen");
        node.put("placeofbirth_select_1", "England");
        node.put("naturalisation_radios_1", "No");
        node.putArray("ajuploadsupporting_multiupload_1");
        node.putArray("onbehalfofminordeclaration_checkboxes_1").add(CitizenApplicationMapper.MINOR_DECLARATION);
        node.putArray("ajconsent_checkboxes_1").add(CitizenApplicationMapper.DECLARATION);
        node.put("submittersemailaddress_email_1", "j.smith@example.com");
        node.put("contacttelephonenumber_number_1", "01904 000000");
        return node;
    }

    private static void setDate(ObjectNode node, LocalDate date) {
        node.putObject(CitizenApplicationMapper.MINOR_DATE_OF_BIRTH_FIELD)
            .put("day", Integer.toString(date.getDayOfMonth()))
            .put("month", Integer.toString(date.getMonthValue()))
            .put("year", Integer.toString(date.getYear()));
    }

    private static ObjectNode withSecondParent(ObjectNode node) {
        node.put("parentsdetails_radios_1", "Yes");
        node.put("additionalparentdetails_text_1", "John");
        node.put("additionalparentdetails_text_3", " Smith ");
        node.put("additionalparentdetails_text_4", "Father");
        return node;
    }

    @Test
    void mapsACompleteMinorDraftToAMinorCaseThatPassesTheMinorValidation() {
        DeedPollPatch patch = CitizenApplicationMapper.toPatch(minorAnswers(AGED_TEN), citizenship("Section 1 (1)"),
            RECEIVED);

        assertThat(patch.get("type")).isEqualTo(DeedPollType.Minor);
        assertThat(patch.get("newForename")).isEqualTo("Sam");
        assertThat(patch.has("newMiddleName")).isFalse();
        assertThat(patch.get("newSurname")).isEqualTo("Smith");
        assertThat(patch.get("oldForename")).isEqualTo("Samuel");
        assertThat(patch.get("oldMiddleName")).isEqualTo("Lee");
        assertThat(patch.get("oldSurname")).isEqualTo("Brown");
        assertThat(patch.get("parents")).isEqualTo("Jane Mary Smith");
        assertThat(patch.get("representativeName")).isEqualTo("Jane Mary Smith");
        assertThat(patch.get("parentRelationship")).isEqualTo("Mother");
        assertThat(patch.has("secondParentName")).isFalse();
        assertThat(patch.has("secondParentRelationship")).isFalse();
        for (String prefix : List.of("applicant", "representative")) {
            assertThat(patch.get(prefix + "Address1")).as(prefix).isEqualTo("3 Elm Street");
            assertThat(patch.get(prefix + "Address2")).as(prefix).isEqualTo("North Yorkshire");
            assertThat(patch.get(prefix + "TownCity")).as(prefix).isEqualTo("York");
            assertThat(patch.get(prefix + "Postcode")).as(prefix).isEqualTo("YO1 7HH");
        }
        assertThat(patch.has("representativeCompany")).isFalse();
        assertThat(patch.has("representativeEmail")).isFalse();
        assertThat(patch.has("representativeBuildingNoName")).isFalse();
        assertThat(patch.get("applicantEmail")).isEqualTo("j.smith@example.com");
        assertThat(patch.get("applicantTelephone")).isEqualTo("01904 000000");
        assertThat(patch.get("maritalStatus")).isEqualTo(MaritalStatus.Single);
        assertThat(patch.dateOf("minorDateOfBirth")).isEqualTo(AGED_TEN.atStartOfDay());
        assertThat(patch.get("ageOfMinor")).isEqualTo(10);
        assertThat(patch.get("ageOfMinorMonths")).isEqualTo(6);
        assertThat(patch.get("inPerson")).isEqualTo(false);
        assertThat(patch.get("postCounter")).isEqualTo(PostCounter.Online);
        assertThat(patch.get("nationality")).isEqualTo(Nationality.BritishCitizen);
        assertThat(patch.get("nationalitySection")).isEqualTo(NationalitySection.Section1);
        assertThat(patch.dateOf("dateReceived")).isEqualTo(RECEIVED.atStartOfDay());

        DeedPoll candidate = new DeedPoll();
        patch.copy().coerceDates().applyTo(candidate);
        assertThat(candidate.getType()).isEqualTo(DeedPollType.Minor);
        assertThat(candidate.getParentRelationship()).isEqualTo("Mother");
        assertThat(DeedPollValidation.validate(ValidationInput.from(candidate))).isEmpty();
    }

    @Test
    void parentsNamesOneOrTwoPeopleWithAndWithoutMiddleNames() {
        ObjectNode noMiddle = minorAnswers(AGED_TEN);
        noMiddle.remove("parentsdetails_text_6");
        assertThat(CitizenApplicationMapper.toPatch(noMiddle, null, RECEIVED).get("parents")).isEqualTo("Jane Smith");
        ObjectNode blankMiddle = minorAnswers(AGED_TEN);
        blankMiddle.put("parentsdetails_text_6", "  ");
        assertThat(CitizenApplicationMapper.toPatch(blankMiddle, null, RECEIVED).get("parents"))
            .isEqualTo("Jane Smith");

        DeedPollPatch two = CitizenApplicationMapper.toPatch(withSecondParent(minorAnswers(AGED_TEN)), null, RECEIVED);
        assertThat(two.get("parents")).isEqualTo("Jane Mary Smith and John Smith");
        assertThat(two.get("representativeName")).isEqualTo("Jane Mary Smith");
        assertThat(two.get("secondParentName")).isEqualTo("John Smith");
        assertThat(two.get("secondParentRelationship")).isEqualTo("Father");
        DeedPoll candidate = new DeedPoll();
        two.copy().coerceDates().applyTo(candidate);
        assertThat(candidate.getParents()).isEqualTo("Jane Mary Smith and John Smith");
        assertThat(candidate.getParentRelationship()).isEqualTo("Mother");
        assertThat(candidate.getSecondParentName()).isEqualTo("John Smith");
        assertThat(candidate.getSecondParentRelationship()).isEqualTo("Father");
        assertThat(candidate.getRepresentativeName()).isEqualTo("Jane Mary Smith");

        ObjectNode bothMiddle = withSecondParent(minorAnswers(AGED_TEN));
        bothMiddle.put("additionalparentdetails_text_2", " Paul  James ");
        assertThat(CitizenApplicationMapper.toPatch(bothMiddle, null, RECEIVED).get("parents"))
            .isEqualTo("Jane Mary Smith and John Paul James Smith");
    }

    private static Period ageOf(LocalDate dateOfBirth, LocalDate received) {
        DeedPollPatch patch = CitizenApplicationMapper.toPatch(minorAnswers(dateOfBirth), null, received);
        return Period.of((Integer) patch.get("ageOfMinor"), (Integer) patch.get("ageOfMinorMonths"), 0);
    }

    private static List<String> dateRefusal(LocalDate dateOfBirth, LocalDate received) {
        try {
            CitizenApplicationMapper.toPatch(minorAnswers(dateOfBirth), null, received);
        } catch (InvalidInputError refused) {
            return refused.errors().stream().map(error -> error.field() + ": " + error.message()).toList();
        }
        throw new AssertionError("expected a refusal");
    }

    @Test
    void theAgeIsTakenOnTheDayReceivedAtItsEdges() {
        assertThat(ageOf(RECEIVED, RECEIVED)).isEqualTo(Period.of(0, 0, 0));
        assertThat(ageOf(RECEIVED.minusYears(18).plusDays(1), RECEIVED)).isEqualTo(Period.of(17, 11, 0));
        assertThat(ageOf(RECEIVED.minusYears(16), RECEIVED)).isEqualTo(Period.of(16, 0, 0));
        assertThat(ageOf(RECEIVED.minusYears(15).minusMonths(3).minusDays(2), RECEIVED))
            .isEqualTo(Period.of(15, 3, 0));
        assertThat(ageOf(RECEIVED.minusMonths(1).plusDays(1), RECEIVED)).isEqualTo(Period.of(0, 0, 0));

        assertThat(dateRefusal(RECEIVED.minusYears(18), RECEIVED)).containsExactly(
            "minorsdateofbirthandstatus_date_1: The minor must be under 18 on the day the application is received");
        assertThat(dateRefusal(RECEIVED.plusDays(1), RECEIVED))
            .containsExactly("minorsdateofbirthandstatus_date_1: The date of birth must be in the past");

        LocalDate leapDay = LocalDate.of(2008, 2, 29);
        assertThat(ageOf(leapDay, LocalDate.of(2026, 2, 28))).isEqualTo(Period.of(17, 11, 0));
        assertThat(dateRefusal(leapDay, LocalDate.of(2026, 3, 1))).containsExactly(
            "minorsdateofbirthandstatus_date_1: The minor must be under 18 on the day the application is received");
    }

    @Test
    void theMinorAgeHelperAgreesWithTheMapping() {
        assertThat(CitizenApplicationMapper.minorAge(minorAnswers(AGED_TEN), RECEIVED))
            .contains(new CitizenApplicationMapper.MinorAge(AGED_TEN, Period.between(AGED_TEN, RECEIVED)));
        assertThat(CitizenApplicationMapper.minorAge(minorAnswers(RECEIVED.minusYears(18)), RECEIVED)).isEmpty();
        assertThat(CitizenApplicationMapper.minorAge(answers(), RECEIVED)).isEmpty();
        assertThat(CitizenApplicationMapper.minorAge(null, RECEIVED)).isEmpty();
    }

    @Test
    void refusesADateOfBirthThatIsNotARealDate() {
        List<JsonNode> refusals = List.of(
            JSON.createObjectNode().put("day", "31").put("month", "2").put("year", "2016"),
            JSON.createObjectNode().put("day", "1x").put("month", "2").put("year", "2016"),
            JSON.createObjectNode().put("day", "-1").put("month", "2").put("year", "2016"),
            JSON.createObjectNode().put("day", "").put("month", "2").put("year", "2016"),
            JSON.createObjectNode().put("day", "1").put("month", "2").put("year", "20160"),
            JSON.createObjectNode().put("day", 1).put("month", 2).put("year", 2016),
            JSON.createObjectNode().put("month", "2").put("year", "2016"),
            JSON.createObjectNode().put("day", "1").put("month", "2").put("year", "999"),
            JSON.createArrayNode().add("1").add("2").add("2016"),
            JSON.getNodeFactory().textNode("2016-02-01"));
        for (JsonNode refusal : refusals) {
            ObjectNode a = minorAnswers(AGED_TEN);
            a.set(CitizenApplicationMapper.MINOR_DATE_OF_BIRTH_FIELD, refusal);
            assertThat(refusedFields(a, null)).as(refusal.toString())
                .containsExactly(CitizenApplicationMapper.MINOR_DATE_OF_BIRTH_FIELD);
        }
        ObjectNode padded = minorAnswers(AGED_TEN);
        padded.putObject(CitizenApplicationMapper.MINOR_DATE_OF_BIRTH_FIELD)
            .put("day", "05").put("month", "08").put("year", "2016");
        assertThat(CitizenApplicationMapper.toPatch(padded, null, RECEIVED).dateOf("minorDateOfBirth"))
            .isEqualTo(LocalDate.of(2016, 8, 5).atStartOfDay());
    }

    @Test
    void refusesAMarriedMinorAndAMissingOrUnknownStatus() {
        ObjectNode married = minorAnswers(AGED_TEN);
        married.put("minorsmaritalstatus_radios_1", "Yes");
        assertThatThrownBy(() -> CitizenApplicationMapper.toPatch(married, null, RECEIVED))
            .isInstanceOfSatisfying(InvalidInputError.class, refused -> assertThat(refused.errors()).containsExactly(
                new FieldError("minorsmaritalstatus_radios_1",
                    "A minor who is or has been married or in a civil partnership must apply as an adult")));
        ObjectNode missing = minorAnswers(AGED_TEN);
        missing.remove("minorsmaritalstatus_radios_1");
        assertThat(refusedFields(missing, null)).containsExactly("minorsmaritalstatus_radios_1");
        ObjectNode unknown = minorAnswers(AGED_TEN);
        unknown.put("minorsmaritalstatus_radios_1", "Single");
        assertThat(refusedFields(unknown, null)).containsExactly("minorsmaritalstatus_radios_1");
    }

    @Test
    void theSecondParentIsRequiredOnYesAndRefusedOnNo() {
        for (String field : List.of("additionalparentdetails_text_1", "additionalparentdetails_text_3",
            "additionalparentdetails_text_4")) {
            ObjectNode a = withSecondParent(minorAnswers(AGED_TEN));
            a.remove(field);
            assertThat(refusedFields(a, null)).as(field).containsExactly(field);
        }
        ObjectNode full = withSecondParent(minorAnswers(AGED_TEN));
        full.put("additionalparentdetails_text_2", "Paul");
        for (String field : List.of("additionalparentdetails_text_1", "additionalparentdetails_text_2",
            "additionalparentdetails_text_3", "additionalparentdetails_text_4")) {
            ObjectNode a = minorAnswers(AGED_TEN);
            a.set(field, full.get(field));
            assertThat(refusedFields(a, null)).as(field).containsExactly(field);
        }
        ObjectNode missing = minorAnswers(AGED_TEN);
        missing.remove("parentsdetails_radios_1");
        assertThat(refusedFields(missing, null)).containsExactly("parentsdetails_radios_1");
        ObjectNode unknown = minorAnswers(AGED_TEN);
        unknown.put("parentsdetails_radios_1", "Maybe");
        assertThat(refusedFields(unknown, null)).containsExactly("parentsdetails_radios_1");
    }

    @Test
    void refusesEachMissingRequiredMinorAnswerByFieldName() {
        for (String field : List.of("journeytype_radios_1", "parentsdetails_text_5", "parentsdetails_text_4",
            "parentsdetails_text_2", "parentsdetails_address_1", "minorsnewname_text_1", "minorsnewname_text_3",
            "minorsoldname_text_1", "minorsoldname_text_3", "minorsdateofbirthandstatus_date_1",
            "onbehalfofminordeclaration_checkboxes_1", "ajconsent_checkboxes_1", "ajnationality_radios_1",
            "submittersemailaddress_email_1", "contacttelephonenumber_number_1")) {
            ObjectNode a = minorAnswers(AGED_TEN);
            a.remove(field);
            assertThat(refusedFields(a, null)).as(field).containsExactly(field);
        }
    }

    @Test
    void refusesEachOverlongMinorAnswerByFieldName() {
        ObjectNode longest = withSecondParent(minorAnswers(AGED_TEN));
        for (String field : List.of("parentsdetails_text_5", "parentsdetails_text_6", "parentsdetails_text_4",
            "parentsdetails_text_2", "additionalparentdetails_text_1", "additionalparentdetails_text_2",
            "additionalparentdetails_text_3", "additionalparentdetails_text_4")) {
            longest.put(field, "x".repeat(100));
            ObjectNode a = withSecondParent(minorAnswers(AGED_TEN));
            a.put(field, "x".repeat(101));
            assertThat(refusedFields(a, null)).as(field).containsExactly(field);
        }
        assertThatCode(() -> CitizenApplicationMapper.toPatch(longest, null, RECEIVED)).doesNotThrowAnyException();
        ObjectNode city = minorAnswers(AGED_TEN);
        ((ObjectNode) city.get("parentsdetails_address_1")).put("city", "x".repeat(101));
        assertThat(refusedFields(city, null)).containsExactly("parentsdetails_address_1");
        ObjectNode name = minorAnswers(AGED_TEN);
        name.put("minorsnewname_text_1", "x".repeat(1001));
        assertThat(refusedFields(name, null)).containsExactly("minorsnewname_text_1");
    }

    @Test
    void theMinorDeclarationIsTheSentenceAsAStringOrInAList() {
        ObjectNode asString = minorAnswers(AGED_TEN);
        asString.put("onbehalfofminordeclaration_checkboxes_1", CitizenApplicationMapper.MINOR_DECLARATION);
        assertThat(CitizenApplicationMapper.toPatch(asString, null, RECEIVED).get("type"))
            .isEqualTo(DeedPollType.Minor);
        for (JsonNode refusal : List.of(JSON.getNodeFactory().textNode("agreed"),
            JSON.getNodeFactory().textNode(CitizenApplicationMapper.DECLARATION),
            JSON.createArrayNode().add(CitizenApplicationMapper.MINOR_DECLARATION.replace(".", "")))) {
            ObjectNode a = minorAnswers(AGED_TEN);
            a.set("onbehalfofminordeclaration_checkboxes_1", refusal);
            assertThat(refusedFields(a, null)).as(refusal.toString())
                .containsExactly("onbehalfofminordeclaration_checkboxes_1");
        }
    }

    private static final List<String> ADULT_ONLY = List.of("ajyourself_radios_1", "legalrepresentative_text_1",
        "legalrepresentative_email_1", "legalrepresentative_address_1", "ajnewname_text_1", "ajnewname_text_2",
        "ajnewname_text_3", "ajoldname_text_1", "ajoldname_text_2", "ajoldname_text_3",
        "applicantsaddress_address_1", "ajcurrentstatus_radios_1", "dateofbirth_date_1");

    private static final List<String> MINOR_ONLY = List.of("parentsdetails_text_5", "parentsdetails_text_6",
        "parentsdetails_text_4", "parentsdetails_text_2", "parentsdetails_address_1", "parentsdetails_radios_1",
        "additionalparentdetails_text_1", "additionalparentdetails_text_2", "additionalparentdetails_text_3",
        "additionalparentdetails_text_4", "minorsnewname_text_1", "minorsnewname_text_2", "minorsnewname_text_3",
        "minorsoldname_text_1", "minorsoldname_text_2", "minorsoldname_text_3", "minorsmaritalstatus_radios_1",
        "minorsdateofbirthandstatus_date_1", "onbehalfofminordeclaration_checkboxes_1");

    @Test
    void theRouteListsAreTheMappingTablesRouteOnlyFields() {
        assertThat(routeOnly("Adult route only; refused on the minor route.")).containsExactlyInAnyOrderElementsOf(
            ADULT_ONLY);
        assertThat(routeOnly("Minor route only; refused on the adult route.")).containsExactlyInAnyOrderElementsOf(
            MINOR_ONLY);
    }

    private static List<String> routeOnly(String marker) {
        return CitizenAnswerMapping.entries().values().stream()
            .filter(entry -> entry.rule().contains(marker))
            .map(CitizenAnswerMapping.Entry::field)
            .toList();
    }

    @Test
    void eachRouteRefusesTheOtherRoutesAnswersByName() {
        ObjectNode adult = representedAnswers(CitizenApplicationMapper.LEGAL_REPRESENTATIVE);
        ObjectNode minor = withSecondParent(minorAnswers(AGED_TEN));
        minor.put("additionalparentdetails_text_2", "Paul");
        minor.put("minorsnewname_text_2", "Alex");
        adult.put("ajoldname_text_2", "Lee");
        for (String field : ADULT_ONLY) {
            ObjectNode a = minorAnswers(AGED_TEN);
            a.set(field, adult.get(field));
            assertThat(refusedFields(a, null)).as(field).containsExactly(field);
        }
        for (String field : MINOR_ONLY) {
            ObjectNode a = answers();
            a.set(field, minor.get(field));
            assertThat(refusedFields(a, null)).as(field).containsExactly(field);
        }
    }

    @Test
    void withNoKnownRouteNeitherRoutesAnswersAreRefused() {
        ObjectNode a = minorAnswers(AGED_TEN);
        a.put("journeytype_radios_1", "Child");
        a.put("ajnewname_text_1", "Sam");
        assertThat(refusedFields(a, null)).containsExactly("journeytype_radios_1");
    }

    @Test
    void theThreeUploadAnswersAreAcceptedOnEitherRouteAndStoreNothing() {
        List<String> uploads = List.of("ajuploadsupporting_multiupload_1",
            "consentlettertolodgeonbehalfofanadult_multiupload_1", "minorsconsentletter_multiupload_1");
        for (ObjectNode route : List.of(answers(), minorAnswers(AGED_TEN))) {
            ObjectNode with = route.deepCopy();
            uploads.forEach(field -> with.putArray(field).add("file.pdf"));
            ObjectNode without = route.deepCopy();
            uploads.forEach(without::remove);
            assertThat(CitizenApplicationMapper.toPatch(with, null, RECEIVED).values())
                .isEqualTo(CitizenApplicationMapper.toPatch(without, null, RECEIVED).values());
        }
        uploads.forEach(field -> assertThat(CitizenAnswerMapping.entries().get(field).stored()).as(field).isFalse());
    }

    @Test
    void theAgeQuestionsThatAreNotBuiltAreUnknownAnswers() {
        for (String field : List.of("minorsdateofbirthandstatus_number_1", "minorsdateofbirthandstatus_radios_1")) {
            ObjectNode a = minorAnswers(AGED_TEN);
            a.put(field, "16");
            assertThat(refusedFields(a, null)).as(field).containsExactly("answers." + field);
        }
    }

    @Test
    void minorColumnsAreReportedUnderTheirMinorJourneyField() {
        Map<String, String> expected = Map.ofEntries(
            Map.entry("newForename", "minorsnewname_text_1"), Map.entry("newMiddleName", "minorsnewname_text_2"),
            Map.entry("newSurname", "minorsnewname_text_3"), Map.entry("oldForename", "minorsoldname_text_1"),
            Map.entry("oldMiddleName", "minorsoldname_text_2"), Map.entry("oldSurname", "minorsoldname_text_3"),
            Map.entry("applicantAddress1", "parentsdetails_address_1"),
            Map.entry("applicantPostcode", "parentsdetails_address_1"),
            Map.entry("representativeTownCity", "parentsdetails_address_1"),
            Map.entry("maritalStatus", "minorsmaritalstatus_radios_1"),
            Map.entry("ageOfMinor", "minorsdateofbirthandstatus_date_1"),
            Map.entry("ageOfMinorMonths", "minorsdateofbirthandstatus_date_1"),
            Map.entry("minorDateOfBirth", "minorsdateofbirthandstatus_date_1"),
            Map.entry("parents", "parentsdetails_text_5"),
            Map.entry("applicantEmail", "submittersemailaddress_email_1"),
            Map.entry("nationality", "ajnationality_radios_1"));
        expected.forEach((column, field) ->
            assertThat(CitizenApplicationMapper.journeyField(column, DeedPollType.Minor)).as(column).isEqualTo(field));
        assertThat(CitizenApplicationMapper.journeyField("newForename", DeedPollType.Adult))
            .isEqualTo("ajnewname_text_1");
        assertThat(CitizenApplicationMapper.journeyField("newForename", null)).isEqualTo("ajnewname_text_1");
        assertThat(CitizenApplicationMapper.journeyField("urgency", DeedPollType.Minor)).isEqualTo("answers");

        ObjectNode a = minorAnswers(AGED_TEN);
        a.put("minorsnewname_text_1", "x".repeat(1001));
        assertThat(refusedFields(a, null)).containsExactly("minorsnewname_text_1");
    }

    @Test
    void noMinorValueReachesARefusal() {
        ObjectNode a = withSecondParent(minorAnswers(LocalDate.of(2001, 4, 13)));
        a.put("parentsdetails_text_5", "Zebedeeforename");
        a.put("parentsdetails_text_2", "Secretrelation" + "x".repeat(100));
        a.put("additionalparentdetails_text_4", "Hiddenrelation" + "y".repeat(100));
        a.put("minorsmaritalstatus_radios_1", "Secretmarital");
        a.put("parentsdetails_radios_1", "Secretchoice");
        a.put("ajnewname_text_1", "Strayadultname");
        assertThatThrownBy(() -> CitizenApplicationMapper.toPatch(a, null, RECEIVED))
            .isInstanceOfSatisfying(InvalidInputError.class, refused -> {
                List<String> text = new ArrayList<>();
                text.add(refused.getMessage());
                refused.errors().forEach(error -> text.add(error.field() + " " + error.message()));
                String all = String.join("\n", text).toLowerCase(java.util.Locale.ROOT);
                assertThat(all).doesNotContain("zebedee", "secretrelation", "hiddenrelation", "secretmarital",
                    "secretchoice", "strayadult", "2001", "13", "xxxxxxxxxx", "yyyyyyyyyy");
            });
    }

    // --- What the citizen asks the court to consider (plan 20261217-citizen-court-consideration) ---

    private static final String CONSIDERATIONS = "courtconsideration_checkboxes_1";
    private static final String DETAILS = "courtconsideration_textarea_1";

    private static ObjectNode considering(ObjectNode route, String details, String... ticked) {
        ObjectNode a = route.deepCopy();
        var list = a.putArray(CONSIDERATIONS);
        for (String tick : ticked) {
            list.add(tick);
        }
        if (details != null) {
            a.put(DETAILS, details);
        }
        return a;
    }

    private static List<ObjectNode> bothRoutes() {
        return List.of(answers(), minorAnswers(AGED_TEN));
    }

    private static List<FieldError> refusals(JsonNode answers) {
        try {
            CitizenApplicationMapper.toPatch(answers, null, RECEIVED);
        } catch (InvalidInputError refused) {
            return refused.errors();
        }
        throw new AssertionError("expected a refusal");
    }

    @Test
    void reasonsAreStoredInTheFixedOrderWithTheTrimmedDetailsOnEitherRoute() {
        for (ObjectNode route : bothRoutes()) {
            DeedPollPatch patch = CitizenApplicationMapper.toPatch(
                considering(route, "  Synthetic reason text.  ", "Other", "NonPublication", "DomesticAbuse"),
                null, RECEIVED);
            assertThat(patch.get("citizenConsiderations"))
                .isEqualTo(List.of("NonPublication", "DomesticAbuse", "Other"));
            assertThat(patch.get("citizenConsiderationDetails")).isEqualTo("Synthetic reason text.");

            DeedPoll entity = new DeedPoll();
            patch.copy().coerceDates().applyTo(entity);
            assertThat(entity.getCitizenConsiderations()).containsExactly("NonPublication", "DomesticAbuse", "Other");
        }
    }

    @Test
    void everyReasonCodeIsAccepted() {
        assertThat(CitizenApplicationMapper.CONSIDERATION_REASONS).containsExactly("NonPublication", "DomesticAbuse",
            "SeparatedOrEstranged", "DeclarantRequirementsNotMet", "Other");
        for (String reason : CitizenApplicationMapper.CONSIDERATION_REASONS) {
            assertThat(uk.gov.hmcts.reform.deedpoll.domain.referrals.ReferralReason.valueOf(reason)).isNotNull();
            DeedPollPatch patch = CitizenApplicationMapper.toPatch(considering(answers(), "Why", reason), null,
                RECEIVED);
            assertThat(patch.get("citizenConsiderations")).as(reason).isEqualTo(List.of(reason));
        }
    }

    @Test
    void noneAloneStoresTheEmptyListAndNoDetails() {
        for (ObjectNode route : bothRoutes()) {
            DeedPollPatch patch = CitizenApplicationMapper.toPatch(considering(route, "   ", "None"), null, RECEIVED);
            assertThat(patch.get("citizenConsiderations")).isEqualTo(List.of());
            assertThat(patch.has("citizenConsiderationDetails")).isFalse();
            DeedPoll entity = new DeedPoll();
            patch.copy().coerceDates().applyTo(entity);
            assertThat(entity.getCitizenConsiderations()).isEmpty();
            assertThat(entity.getCitizenConsiderationDetails()).isNull();
        }
    }

    @Test
    void singleTickPostedAsOneStringIsOneTick() {
        ObjectNode a = answers();
        a.put(CONSIDERATIONS, "None");
        assertThat(CitizenApplicationMapper.toPatch(a, null, RECEIVED).get("citizenConsiderations"))
            .isEqualTo(List.of());
        a.put(CONSIDERATIONS, "Other");
        a.put(DETAILS, "Why");
        assertThat(CitizenApplicationMapper.toPatch(a, null, RECEIVED).get("citizenConsiderations"))
            .isEqualTo(List.of("Other"));
    }

    @Test
    void draftWithoutTheAnswerSetsNeitherColumn() {
        for (ObjectNode route : bothRoutes()) {
            DeedPollPatch patch = CitizenApplicationMapper.toPatch(route, null, RECEIVED);
            assertThat(patch.has("citizenConsiderations")).isFalse();
            assertThat(patch.has("citizenConsiderationDetails")).isFalse();
        }
    }

    @Test
    void eachCourtConsiderationRefusalNamesItsFieldOnEitherRoute() {
        String required = "This answer is required";
        String offRoute = "This answer is not part of this application";
        for (ObjectNode route : bothRoutes()) {
            ObjectNode notText = route.deepCopy();
            notText.putArray(CONSIDERATIONS).add(1);
            ObjectNode detailsAlone = route.deepCopy();
            detailsAlone.put(DETAILS, "Text");
            List<Map.Entry<ObjectNode, FieldError>> cases = List.of(
                Map.entry(considering(route, null), new FieldError(CONSIDERATIONS, required)),
                Map.entry(considering(route, "Why", "Other", "Publish"),
                    new FieldError(CONSIDERATIONS, "This answer is not one of the choices")),
                Map.entry(considering(route, "Why", "Other", "Other"),
                    new FieldError(CONSIDERATIONS, "This answer is selected more than once")),
                Map.entry(considering(route, null, "None", "Other"), new FieldError(CONSIDERATIONS,
                    "'No, there is nothing else' cannot be selected with another answer")),
                Map.entry(notText, new FieldError(CONSIDERATIONS, "This answer is not valid")),
                Map.entry(considering(route, null, "DomesticAbuse"), new FieldError(DETAILS, required)),
                Map.entry(considering(route, " \n ", "DomesticAbuse"), new FieldError(DETAILS, required)),
                Map.entry(considering(route, "\u001B", "DomesticAbuse"), new FieldError(DETAILS, required)),
                Map.entry(considering(route, "Text", "None"), new FieldError(DETAILS, offRoute)),
                Map.entry(detailsAlone, new FieldError(DETAILS, offRoute)));
            cases.forEach(refused -> assertThat(refusals(refused.getKey())).as(refused.getValue().message())
                .containsExactly(refused.getValue()));
        }
    }

    @Test
    void theDetailsCountALineBreakOnceUpToExactlyOneThousand() {
        // 999 letters and one CRLF: 1,000 counted, 1,001 sent.
        String atTheCap = "a".repeat(499) + "\r\n" + "b".repeat(500);
        assertThat(atTheCap).hasSize(1001);
        DeedPollPatch patch = CitizenApplicationMapper.toPatch(considering(answers(), atTheCap, "Other"), null,
            RECEIVED);
        // Stored with the line break counted once, so the text fits a referral's notes whole.
        assertThat(patch.get("citizenConsiderationDetails")).isEqualTo("a".repeat(499) + "\n" + "b".repeat(500));

        String overTheCap = "a".repeat(500) + "\r\n" + "b".repeat(500);
        assertThat(refusals(considering(answers(), overTheCap, "Other"))).containsExactly(
            new FieldError(DETAILS, "This answer must be 1,000 characters or fewer"));
        // Surrounding whitespace is trimmed before it is counted.
        assertThat(CitizenApplicationMapper.toPatch(considering(answers(), "  " + "c".repeat(1000) + "\n ", "Other"),
            null, RECEIVED).get("citizenConsiderationDetails")).isEqualTo("c".repeat(1000));
    }

    @Test
    void theEvidenceUploadAnswerIsAcceptedOnEitherRouteAndStoresNothing() {
        for (ObjectNode route : bothRoutes()) {
            ObjectNode with = considering(route, null, "None");
            with.putArray("courtconsiderationdocuments_multiupload_1").add("file.pdf");
            assertThat(CitizenApplicationMapper.toPatch(with, null, RECEIVED).values())
                .isEqualTo(CitizenApplicationMapper.toPatch(considering(route, null, "None"), null, RECEIVED)
                    .values());
        }
        assertThat(CitizenAnswerMapping.entries().get("courtconsiderationdocuments_multiupload_1").stored()).isFalse();
    }

    @Test
    void noCourtConsiderationValueReachesARefusal() {
        ObjectNode a = considering(answers(), "Secretdetails" + "z".repeat(1000), "Secretcode", "Other");
        String all = refusals(a).stream().map(error -> error.field() + " " + error.message())
            .reduce("", String::concat).toLowerCase(java.util.Locale.ROOT);
        assertThat(all).doesNotContain("secret", "zzzzzzzzzz");
        ObjectNode b = considering(answers(), "Secretdetails" + "z".repeat(1000), "Other");
        String longOne = refusals(b).stream().map(error -> error.field() + " " + error.message())
            .reduce("", String::concat).toLowerCase(java.util.Locale.ROOT);
        assertThat(longOne).doesNotContain("secret", "zzzzzzzzzz");
    }

    @Test
    void theMappingTableIsPinnedToTheJourneyAndTheDocument() throws IOException {
        Path fieldsFile = Path.of("src/test/resources/citizen-journey/citizen-journey-fields.json");
        JsonNode pinned = JSON.readTree(fieldsFile.toFile());
        List<String> journey = new ArrayList<>();
        pinned.get("fields").forEach(field -> journey.add(field.asText()));
        assertThat(pinned.get("source").asText()).contains("2022503831c4");

        assertThat(CitizenAnswerMapping.entries().keySet())
            .as("every journey field is mapped or declared unstored, and none is invented")
            .containsExactlyInAnyOrderElementsOf(journey);

        String doc = Files.readString(Path.of("docs/CITIZEN-ANSWER-MAPPING.md"));
        CitizenAnswerMapping.entries().values().forEach(entry -> {
            assertThat(doc).contains("`" + entry.field() + "`");
            if (entry.stored()) {
                for (String column : entry.target().split(", ")) {
                    assertThat(doc).contains("`" + column + "`");
                }
            }
        });
    }
}
