package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollPatch;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;
import uk.gov.hmcts.reform.deedpoll.entity.enums.MaritalStatus;
import uk.gov.hmcts.reform.deedpoll.entity.enums.Nationality;
import uk.gov.hmcts.reform.deedpoll.entity.enums.NationalitySection;
import uk.gov.hmcts.reform.deedpoll.entity.enums.PostCounter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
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
        ObjectNode minor = answers();
        minor.put("journeytype_radios_1", "Minor");
        assertThat(refusedFields(minor, null)).containsExactly("journeytype_radios_1");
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
            assertThat(CitizenApplicationMapper.journeyField(column)).as(column).isEqualTo(field));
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
