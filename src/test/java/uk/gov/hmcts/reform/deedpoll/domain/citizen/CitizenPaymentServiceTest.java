package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettingsService;
import uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayClient;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayProperties;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayStatus;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayUnavailable;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayment;
import uk.gov.hmcts.reform.deedpoll.govukpay.NewGovUkPayment;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenEvidenceRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Draft;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The start's edges a stub server cannot easily reach: configuration gaps and a create that cannot be recorded. */
class CitizenPaymentServiceTest {

    private static final CitizenCaller CALLER = new CitizenCaller("citizen-uid-1");
    private static final UUID DRAFT = UUID.randomUUID();
    private static final String RETURN_URL = "https://deed-poll-web.example.net/payment/return";
    /** The journey's answers for a complete adult application, as stored. */
    private static final String COMPLETE = """
        {"journeytype_radios_1": "Adult", "ajyourself_radios_1": "Yes, I am changing my own name",
         "ajnewname_text_1": "Alexandra", "ajnewname_text_3": "Okonkwo",
         "ajoldname_text_1": "Alexander", "ajoldname_text_3": "Smith",
         "applicantsaddress_address_1": {"address_line_one": "12 Cedar Road", "city": "Leeds",
           "postcode": "LS1 4AB", "country": "England"},
         "ajcurrentstatus_radios_1": "Widowed", "ajnationality_radios_1": "British citizen",
         "ajconsent_checkboxes_1": ["By ticking this box, I declare that all the information provided is true and \
        documents provided are genuine"],
         "submittersemailaddress_email_1": "a.okonkwo@example.com",
         "contacttelephonenumber_number_1": "+44 7700 900123"}
        """;

    private final CitizenApplicationRepository drafts = mock(CitizenApplicationRepository.class);
    private final CitizenPaymentRepository payments = mock(CitizenPaymentRepository.class);
    private final ProcessSettingsService settings = mock(ProcessSettingsService.class);
    private final GovUkPayClient pay = mock(GovUkPayClient.class);
    private final AuditTrail audit = mock(AuditTrail.class);
    private final CitizenEvidenceRepository evidence = mock(CitizenEvidenceRepository.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);

    @BeforeEach
    void draftAndFee() {
        draftWith(COMPLETE);
        when(settings.feeAmountPence()).thenReturn(Optional.of(4200));
        when(pay.configured()).thenReturn(true);
        when(evidence.heldFields(DRAFT, CALLER.uid())).thenReturn(EnumSet.of(EvidenceField.SUPPORTING_DOCUMENTS));
        when(payments.latest(DRAFT, CALLER.uid())).thenReturn(Optional.empty());
        when(payments.claim(any(), anyString(), any(), anyInt(), anyString(), anyInt())).thenReturn(true);
    }

    private void draftWith(String answers) {
        when(drafts.find(DRAFT, CALLER.uid())).thenReturn(Optional.of(new Draft(DRAFT, answers, "[]", null, 1, 1,
            Instant.now(), Instant.now(), Instant.now().plusSeconds(3600))));
    }

    private CitizenPaymentService service(String returnUrl) {
        return service(returnUrl, new MockEnvironment().withProperty(PaymentGateChoice.API_KEY_PROPERTY, "key"));
    }

    private CitizenPaymentService service(String returnUrl, MockEnvironment environment) {
        return new CitizenPaymentService(drafts, payments, settings, pay,
            new GovUkPayProperties(null, "key", returnUrl, Duration.ofSeconds(1), Duration.ofSeconds(1)), audit,
            transactions, environment, new ObjectMapper(), evidence);
    }

    private CitizenPaymentService service() {
        return service(RETURN_URL);
    }

    private static GovUkPayment created(String reference, long amount) {
        return new GovUkPayment("pay-unit-0001", amount, reference, GovUkPayStatus.CREATED, false,
            "https://card.payments.service.gov.uk/secure/x");
    }

    private String sentReference() {
        ArgumentCaptor<NewGovUkPayment> sent = ArgumentCaptor.forClass(NewGovUkPayment.class);
        verify(pay).create(sent.capture());
        return sent.getValue().reference();
    }

    @Test
    @DisplayName("an unknown draft is the 404 before any configuration is consulted")
    void draftFirst() {
        when(drafts.find(DRAFT, CALLER.uid())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(NotFoundError.class);
        assertThatThrownBy(() -> service().status(CALLER, DRAFT)).isInstanceOf(NotFoundError.class);
        verifyNoInteractions(settings, payments);
    }

    @Test
    @DisplayName("a draft submit would refuse is 400 naming journey fields, before anything is claimed or sent")
    void unmappableDraft() {
        draftWith("{\"journeytype_radios_1\": \"Adult\", \"ajyourself_radios_1\": \"Not one of the choices\"}");

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOfSatisfying(InvalidInputError.class,
            refused -> assertThat(refused.errors()).extracting(FieldError::field).contains("ajyourself_radios_1")
                .allMatch(field -> field.matches("[a-z]+_[a-z]+_[0-9]+")));
        verify(payments, never()).claim(any(), anyString(), any(), anyInt(), anyString(), anyInt());
        verify(payments, never()).bind(any(), anyString(), anyString());
        verify(pay, never()).create(any());
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("an incomplete draft is 400 too: the same completeness check submit applies")
    void incompleteDraft() {
        draftWith("{}");

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(InvalidInputError.class);
        verify(payments, never()).claim(any(), anyString(), any(), anyInt(), anyString(), anyInt());
    }

    @Test
    @DisplayName("a draft holding no supporting documents is 400 on that field, before anything is claimed or sent")
    void noSupportingDocuments() {
        when(evidence.heldFields(DRAFT, CALLER.uid())).thenReturn(EnumSet.noneOf(EvidenceField.class));

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOfSatisfying(InvalidInputError.class,
            refused -> assertThat(refused.errors()).extracting(FieldError::field)
                .containsExactly("ajuploadsupporting_multiupload_1"));
        verify(payments, never()).claim(any(), anyString(), any(), anyInt(), anyString(), anyInt());
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("the on-behalf branch needs its consent letter too; supporting documents alone are 400 on the letter")
    void onBehalfNeedsConsentLetter() {
        draftWith(COMPLETE.replace("Yes, I am changing my own name", CitizenApplicationMapper.ON_BEHALF)
            .replace("\"contacttelephonenumber_number_1\"", """
                "legalrepresentative_text_1": "Sam Carer", "legalrepresentative_email_1": "sam@example.com",
                "legalrepresentative_address_1": {"address_line_one": "1 High St", "city": "Leeds",
                  "postcode": "LS1 1AA", "country": "England"},
                "contacttelephonenumber_number_1\""""));

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOfSatisfying(InvalidInputError.class,
            refused -> assertThat(refused.errors()).extracting(FieldError::field)
                .containsExactly("consentlettertolodgeonbehalfofanadult_multiupload_1"));
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("a paid draft whose answers no longer map is still answered paid: only a create is checked")
    void paidIsNotChecked() {
        draftWith("{}");
        when(payments.latest(DRAFT, CALLER.uid())).thenReturn(Optional.of(new CitizenPaymentRepository.PaymentRow(
            UUID.randomUUID(), "DP-paid", "pay-unit-0001", 4200, "success", Instant.now())));
        when(pay.get("pay-unit-0001")).thenReturn(new GovUkPayment("pay-unit-0001", 4200, "DP-paid",
            GovUkPayStatus.SUCCESS, true, null));

        assertThat(service().start(CALLER, DRAFT).state()).isEqualTo(CitizenPaymentState.SUCCESS);
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("a draft whose payment ended unpaid is checked before its replacement is created")
    void replacementIsChecked() {
        draftWith("{}");
        for (GovUkPayStatus status : new GovUkPayStatus[] {GovUkPayStatus.FAILED, GovUkPayStatus.CANCELLED,
            GovUkPayStatus.ERROR}) {
            when(payments.latest(DRAFT, CALLER.uid())).thenReturn(Optional.of(
                new CitizenPaymentRepository.PaymentRow(UUID.randomUUID(), "DP-ended", "pay-unit-0001", 4200,
                    status.wire(), Instant.now())));
            when(pay.get("pay-unit-0001")).thenReturn(new GovUkPayment("pay-unit-0001", 4200, "DP-ended", status,
                true, null));

            assertThatThrownBy(() -> service().start(CALLER, DRAFT))
                .as(status.wire()).isInstanceOf(InvalidInputError.class);
        }
        verify(payments, never()).claim(any(), anyString(), any(), anyInt(), anyString(), anyInt());
        verify(pay, never()).create(any());
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("a draft whose payment is in progress is answered its payment page whatever its answers now say")
    void inProgressIsNotChecked() {
        draftWith("{}");
        String page = "https://card.payments.service.gov.uk/secure/in-progress";
        when(payments.latest(DRAFT, CALLER.uid())).thenReturn(Optional.of(new CitizenPaymentRepository.PaymentRow(
            UUID.randomUUID(), "DP-live", "pay-unit-0001", 4200, GovUkPayStatus.STARTED.wire(), Instant.now())));
        when(pay.get("pay-unit-0001")).thenReturn(new GovUkPayment("pay-unit-0001", 4200, "DP-live",
            GovUkPayStatus.STARTED, false, page));

        assertThat(service().start(CALLER, DRAFT).nextUrl()).isEqualTo(page);
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("no return page configured is 503 before anything is claimed or sent")
    void noReturnUrl() {
        assertThatThrownBy(() -> service(null).start(CALLER, DRAFT))
            .isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(payments, never()).claim(any(), anyString(), any(), anyInt(), anyString(), anyInt());
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("with the stand-in chosen, a key set still starts and reads nothing: submit would refuse the payment")
    void standInChosen() {
        MockEnvironment standIn = new MockEnvironment()
            .withProperty(PaymentGateChoice.STAND_IN_PROPERTY, "true")
            .withProperty(PaymentGateChoice.API_KEY_PROPERTY, "key");

        assertThatThrownBy(() -> service(RETURN_URL, standIn).start(CALLER, DRAFT))
            .isInstanceOf(CitizenPaymentUnavailableError.class);
        assertThatThrownBy(() -> service(RETURN_URL, standIn).status(CALLER, DRAFT))
            .isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(payments, never()).claim(any(), anyString(), any(), anyInt(), anyString(), anyInt());
        verifyNoInteractions(pay);
    }

    @Test
    @DisplayName("no key is 503 before anything is claimed or sent")
    void noKey() {
        when(pay.configured()).thenReturn(false);

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(payments, never()).claim(any(), anyString(), any(), anyInt(), anyString(), anyInt());
    }

    @Test
    @DisplayName("a paid draft is answered paid with no fee or return page set: they are needed only to create")
    void paidNeedsNoFee() {
        when(settings.feeAmountPence()).thenReturn(Optional.empty());
        when(payments.latest(DRAFT, CALLER.uid())).thenReturn(Optional.of(new CitizenPaymentRepository.PaymentRow(
            UUID.randomUUID(), "DP-paid", "pay-unit-0001", 4200, "success", Instant.now())));
        when(pay.get("pay-unit-0001")).thenReturn(new GovUkPayment("pay-unit-0001", 4200, "DP-paid",
            GovUkPayStatus.SUCCESS, true, null));

        var view = service(null).start(CALLER, DRAFT);

        assertThat(view.state()).isEqualTo(CitizenPaymentState.SUCCESS);
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("the claim is bound to the revision the check read, so a save racing the start refuses it")
    void claimCarriesTheCheckedRevision() {
        when(payments.claim(any(), anyString(), any(), eq(1), anyString(), anyInt())).thenReturn(false);

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(payments).claim(any(), eq(CALLER.uid()), eq(DRAFT), eq(1), anyString(), eq(4200));
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("a claim another start holds is 503 and nothing is sent")
    void claimTaken() {
        when(payments.claim(any(), anyString(), any(), anyInt(), anyString(), anyInt())).thenReturn(false);

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("a create that fails abandons its claim and is never retried")
    void createFails() {
        when(pay.create(any())).thenThrow(mock(GovUkPayUnavailable.class));

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(pay).create(any());
        verify(payments).abandon(any());
        verify(payments, never()).bind(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("a created payment under another reference or amount is abandoned, not bound")
    void createdMismatch() {
        when(pay.create(any())).thenReturn(created("DP-not-ours", 4200));

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(payments).abandon(any());
        verify(payments, never()).bind(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("a created payment with no payment page, or already finished, is recorded and never abandoned")
    void createdWithoutNextUrl() {
        when(payments.bind(any(), anyString(), anyString())).thenReturn(true);
        for (GovUkPayStatus status : new GovUkPayStatus[] {GovUkPayStatus.CREATED, GovUkPayStatus.SUCCESS,
            GovUkPayStatus.CAPTURABLE, GovUkPayStatus.UNKNOWN}) {
            boolean finished = status != GovUkPayStatus.CREATED;
            doAnswer(call -> new GovUkPayment("pay-unit-0001", 4200,
                ((NewGovUkPayment) call.getArgument(0)).reference(), status, finished, null)).when(pay).create(any());

            assertThatThrownBy(() -> service().start(CALLER, DRAFT))
                .as(status.wire()).isInstanceOf(CitizenPaymentUnavailableError.class);
        }
        verify(payments, never()).abandon(any());
        verify(payments, times(4)).bind(any(), anyString(), anyString());
    }

    @Test
    @DisplayName("a recorded payment in progress with no payment page is 503, and nothing is created")
    void inProgressWithoutNextUrl() {
        when(payments.latest(DRAFT, CALLER.uid())).thenReturn(Optional.of(
            new CitizenPaymentRepository.PaymentRow(UUID.randomUUID(), "DP-odd", "pay-unit-0001", 4200,
                GovUkPayStatus.CREATED.wire(), Instant.now())));
        when(pay.get("pay-unit-0001")).thenReturn(new GovUkPayment("pay-unit-0001", 4200, "DP-odd",
            GovUkPayStatus.CREATED, false, null));

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("a payment reported finished with a status that does not end it unpaid is never replaced")
    void finishedButNotEndedIsKept() {
        for (GovUkPayStatus status : new GovUkPayStatus[] {GovUkPayStatus.CREATED, GovUkPayStatus.STARTED,
            GovUkPayStatus.SUBMITTED, GovUkPayStatus.CAPTURABLE, GovUkPayStatus.UNKNOWN}) {
            when(payments.latest(DRAFT, CALLER.uid())).thenReturn(Optional.of(
                new CitizenPaymentRepository.PaymentRow(UUID.randomUUID(), "DP-odd", "pay-unit-0001", 4200,
                    status.wire(), Instant.now())));
            when(pay.get("pay-unit-0001")).thenReturn(new GovUkPayment("pay-unit-0001", 4200, "DP-odd", status,
                true, null));

            assertThatThrownBy(() -> service().start(CALLER, DRAFT))
                .as(status.wire()).isInstanceOf(CitizenPaymentUnavailableError.class);
        }
        verify(payments, never()).claim(any(), anyString(), any(), anyInt(), anyString(), anyInt());
        verify(pay, never()).create(any());
    }

    @Test
    @DisplayName("a created payment whose claim was lost is 503 and the claim is abandoned")
    void claimLost() {
        when(pay.create(any())).thenAnswer(call -> created(((NewGovUkPayment) call.getArgument(0)).reference(),
            4200));
        when(payments.bind(any(), eq("pay-unit-0001"), eq("created"))).thenReturn(false);

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(payments).abandon(any());
        verify(audit, never()).record(any(), any());
    }

    @Test
    @DisplayName("a created payment that cannot be recorded is 503, and the failure is not rethrown as itself")
    void recordFails() {
        when(pay.create(any())).thenAnswer(call -> created(((NewGovUkPayment) call.getArgument(0)).reference(),
            4200));
        when(payments.bind(any(), anyString(), anyString())).thenReturn(true);
        doThrow(new IllegalStateException("audit down")).when(audit).record(any(), any());

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(CitizenPaymentUnavailableError.class)
            .hasMessage(CitizenPaymentUnavailableError.WORDS);
        verify(payments).abandon(any());
    }

    @Test
    @DisplayName("the create is sent the frozen fee, a random reference, fixed words and the configured return page")
    void createBody() {
        when(pay.create(any())).thenAnswer(call -> created(((NewGovUkPayment) call.getArgument(0)).reference(),
            4200));
        when(payments.bind(any(), anyString(), anyString())).thenReturn(true);

        CitizenPaymentService.PaymentView view = service().start(CALLER, DRAFT);

        ArgumentCaptor<NewGovUkPayment> sent = ArgumentCaptor.forClass(NewGovUkPayment.class);
        verify(pay).create(sent.capture());
        assertThat(sent.getValue().amountPence()).isEqualTo(4200);
        assertThat(sent.getValue().description()).isEqualTo(CitizenPaymentService.DESCRIPTION);
        assertThat(sent.getValue().returnUrl()).isEqualTo(RETURN_URL + "/" + DRAFT);
        assertThat(sentReference()).matches("DP-[0-9a-f]{20}").doesNotContain(CALLER.uid());
        assertThat(view.created()).isTrue();
        assertThat(view.toString()).doesNotContain("card.payments");
    }

    @Test
    @DisplayName("references are random")
    void referencesDiffer() {
        assertThat(CitizenPaymentService.newReference()).isNotEqualTo(CitizenPaymentService.newReference());
    }

    // --- The minor route (plan 20261214-citizen-minor-journey) ---

    /** A complete minor's application, made by one parent, with this date of birth, as stored. */
    private static ObjectNode minor(LocalDate dateOfBirth) {
        ObjectNode node = new ObjectMapper().createObjectNode();
        node.put("journeytype_radios_1", "Minor");
        node.put("parentsdetails_text_5", "Jane");
        node.put("parentsdetails_text_4", "Smith");
        node.put("parentsdetails_text_2", "Mother");
        node.putObject("parentsdetails_address_1").put("address_line_one", "3 Elm Street").put("city", "York")
            .put("postcode", "YO1 7HH").put("country", "England");
        node.put("parentsdetails_radios_1", "No");
        node.put("minorsnewname_text_1", "Sam");
        node.put("minorsnewname_text_3", "Smith");
        node.put("minorsoldname_text_1", "Samuel");
        node.put("minorsoldname_text_3", "Brown");
        node.put("minorsmaritalstatus_radios_1", "No");
        node.putObject(CitizenApplicationMapper.MINOR_DATE_OF_BIRTH_FIELD)
            .put("day", Integer.toString(dateOfBirth.getDayOfMonth()))
            .put("month", Integer.toString(dateOfBirth.getMonthValue()))
            .put("year", Integer.toString(dateOfBirth.getYear()));
        node.put("ajnationality_radios_1", "British citizen");
        node.putArray("onbehalfofminordeclaration_checkboxes_1").add(CitizenApplicationMapper.MINOR_DECLARATION);
        node.putArray("ajconsent_checkboxes_1").add(CitizenApplicationMapper.DECLARATION);
        node.put("submittersemailaddress_email_1", "j.smith@example.com");
        node.put("contacttelephonenumber_number_1", "01904 000000");
        return node;
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Europe/London"));
    }

    private void refusedOn(String field) {
        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOfSatisfying(InvalidInputError.class,
            refused -> assertThat(refused.errors()).extracting(FieldError::field).as(field).containsExactly(field));
        verify(payments, never()).claim(any(), anyString(), any(), anyInt(), anyString(), anyInt());
        verify(pay, never()).create(any());
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("a married minor is the 400 submit gives, before anything is claimed or sent")
    void marriedMinor() {
        draftWith(minor(today().minusYears(12)).put("minorsmaritalstatus_radios_1", "Yes").toString());

        refusedOn("minorsmaritalstatus_radios_1");
    }

    @Test
    @DisplayName("a subject aged 18 on the day is the 400 submit gives, before anything is claimed or sent")
    void eighteen() {
        draftWith(minor(today().minusYears(18)).toString());

        refusedOn(CitizenApplicationMapper.MINOR_DATE_OF_BIRTH_FIELD);
    }

    @Test
    @DisplayName("a minor aged 16 without the minor's consent letter is 400 on the letter, nothing claimed or sent")
    void sixteenWithoutTheLetter() {
        draftWith(minor(today().minusYears(16)).toString());

        refusedOn(EvidenceField.MINOR_CONSENT_LETTER.wireName());
    }

    @Test
    @DisplayName("a complete minor's draft starts: a 16-year-old with the letter, a 10-year-old without")
    void completeMinorStarts() {
        when(pay.create(any())).thenAnswer(call -> created(((NewGovUkPayment) call.getArgument(0)).reference(),
            4200));
        when(payments.bind(any(), anyString(), anyString())).thenReturn(true);
        when(evidence.heldFields(DRAFT, CALLER.uid())).thenReturn(
            EnumSet.of(EvidenceField.SUPPORTING_DOCUMENTS, EvidenceField.MINOR_CONSENT_LETTER));
        draftWith(minor(today().minusYears(16)).toString());
        assertThat(service().start(CALLER, DRAFT).created()).isTrue();

        when(evidence.heldFields(DRAFT, CALLER.uid())).thenReturn(EnumSet.of(EvidenceField.SUPPORTING_DOCUMENTS));
        draftWith(minor(today().minusYears(10)).toString());
        assertThat(service().start(CALLER, DRAFT).created()).isTrue();
        verify(pay, times(2)).create(any());
    }
}
