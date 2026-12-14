package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettingsService;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayClient;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayProperties;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayStatus;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayUnavailable;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayment;
import uk.gov.hmcts.reform.deedpoll.govukpay.NewGovUkPayment;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Draft;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository;

import java.time.Duration;
import java.time.Instant;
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

    private final CitizenApplicationRepository drafts = mock(CitizenApplicationRepository.class);
    private final CitizenPaymentRepository payments = mock(CitizenPaymentRepository.class);
    private final ProcessSettingsService settings = mock(ProcessSettingsService.class);
    private final GovUkPayClient pay = mock(GovUkPayClient.class);
    private final AuditTrail audit = mock(AuditTrail.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);

    @BeforeEach
    void draftAndFee() {
        when(drafts.find(DRAFT, CALLER.uid())).thenReturn(Optional.of(new Draft(DRAFT, "{}", "[]", null, 1, 1,
            Instant.now(), Instant.now(), Instant.now().plusSeconds(3600))));
        when(settings.feeAmountPence()).thenReturn(Optional.of(4200));
        when(pay.configured()).thenReturn(true);
        when(payments.latest(DRAFT, CALLER.uid())).thenReturn(Optional.empty());
        when(payments.claim(any(), anyString(), any(), anyString(), anyInt())).thenReturn(true);
    }

    private CitizenPaymentService service(String returnUrl) {
        return service(returnUrl, new MockEnvironment().withProperty(PaymentGateChoice.API_KEY_PROPERTY, "key"));
    }

    private CitizenPaymentService service(String returnUrl, MockEnvironment environment) {
        return new CitizenPaymentService(drafts, payments, settings, pay,
            new GovUkPayProperties(null, "key", returnUrl, Duration.ofSeconds(1), Duration.ofSeconds(1)), audit,
            transactions, environment);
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
    @DisplayName("no return page configured is 503 before anything is claimed or sent")
    void noReturnUrl() {
        assertThatThrownBy(() -> service(null).start(CALLER, DRAFT))
            .isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(payments, never()).claim(any(), anyString(), any(), anyString(), anyInt());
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
        verify(payments, never()).claim(any(), anyString(), any(), anyString(), anyInt());
        verifyNoInteractions(pay);
    }

    @Test
    @DisplayName("no key is 503 before anything is claimed or sent")
    void noKey() {
        when(pay.configured()).thenReturn(false);

        assertThatThrownBy(() -> service().start(CALLER, DRAFT)).isInstanceOf(CitizenPaymentUnavailableError.class);
        verify(payments, never()).claim(any(), anyString(), any(), anyString(), anyInt());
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
    @DisplayName("a claim another start holds is 503 and nothing is sent")
    void claimTaken() {
        when(payments.claim(any(), anyString(), any(), anyString(), anyInt())).thenReturn(false);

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
        verify(payments, never()).claim(any(), anyString(), any(), anyString(), anyInt());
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
}
