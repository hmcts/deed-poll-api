package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntry;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettingsService;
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
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository.PaymentRow;

import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Starts and reads a citizen's GOV.UK Pay payment for their draft (plan 20261208, decisions 2 to 6, 10 and 11).
 *
 * <p><strong>Start is idempotent per draft.</strong> The draft's newest payment is asked about at GOV.UK Pay: one not
 * yet finished is answered again with its {@code next_url}, and nothing is created; a successful one is answered as
 * paid; only one that GOV.UK Pay reports finished and unpaid ({@code failed}, {@code cancelled}, {@code error}, which
 * includes an expired link) is replaced. A status this service does not know is never replaced, because it cannot be
 * told from money taken.
 *
 * <p><strong>A create is sent at most once and never retried.</strong> A claim row with a fresh random reference and
 * the frozen fee is committed first, and V65 allows one claim per draft, so two starts at once cannot take two
 * payments. A failed create abandons its claim: the citizen was never given anywhere to pay. If GOV.UK Pay answered
 * but its id could not be recorded, the payment is an unreferenced orphan that expires unpaid, logged once by its
 * last four characters.
 *
 * <p><strong>A draft that would not become a case is refused at start.</strong> Before a payment is created, the
 * draft is put through submit's own check ({@link CitizenApplicationCheck}), and a refusal is submit's 400, naming
 * journey fields only, with nothing claimed or sent (plan 20261213, decision 6). A draft already paid, or with a
 * payment in progress, is answered as before whatever its answers now say, so its return route can still submit.
 * The claim requires the revision that was checked, so a save racing this start refuses the claim (503) rather than
 * charging for answers nobody checked. The draft stays editable after a payment starts, so a later save can still
 * leave a paid draft that submit refuses.
 *
 * <p>Nothing here runs inside a caller's transaction, because GOV.UK Pay is remote. Nothing logs a {@code uid}, a
 * reference, a {@code next_url}, a response body or a whole payment id.
 */
@Slf4j
@Service
public class CitizenPaymentService {

    /** What the citizen sees on GOV.UK Pay's pages: fixed, and nothing of their application. */
    public static final String DESCRIPTION = "Deed poll application fee";

    /**
     * How long a claim may wait for its create before it is treated as abandoned: well past the longest a create may
     * take (the bounded connect and read timeouts), so a create still in flight is never replaced.
     */
    static final long STALE_CLAIM_SECONDS = 120;

    /** The statuses that end a payment unpaid, and so the only ones a new payment may replace. */
    private static final Set<GovUkPayStatus> ENDED_UNPAID =
        EnumSet.of(GovUkPayStatus.FAILED, GovUkPayStatus.CANCELLED, GovUkPayStatus.ERROR);

    private static final SecureRandom RANDOM = new SecureRandom();

    private final CitizenApplicationRepository drafts;
    private final CitizenPaymentRepository payments;
    private final ProcessSettingsService settings;
    private final GovUkPayClient pay;
    private final GovUkPayProperties properties;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;
    private final CitizenEvidenceRepository evidence;
    /**
     * Whether submit's gate is GOV.UK Pay. While the stand-in is chosen or no key is set, submit would never
     * accept a GOV.UK Pay payment, so none is started or read: a citizen must not pay for a submit that refuses it.
     */
    private final boolean govUkPayChosen;

    public CitizenPaymentService(CitizenApplicationRepository drafts, CitizenPaymentRepository payments,
                                 ProcessSettingsService settings, GovUkPayClient pay, GovUkPayProperties properties,
                                 AuditTrail audit, PlatformTransactionManager transactions, Environment environment,
                                 ObjectMapper json, CitizenEvidenceRepository evidence) {
        this.govUkPayChosen = PaymentGateChoice.of(environment) == PaymentGateChoice.GOVUK_PAY;
        this.drafts = drafts;
        this.payments = payments;
        this.settings = settings;
        this.pay = pay;
        this.properties = properties;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactions);
        this.json = json;
        this.evidence = evidence;
    }

    private void requireGovUkPayChosen() {
        if (!govUkPayChosen || !pay.configured()) {
            throw unavailable("GOV.UK Pay is not the payment gate, or no key is configured");
        }
    }

    /**
     * A draft's payment as the citizen is told it.
     *
     * @param state       GOV.UK Pay's status, or {@link CitizenPaymentState#NOT_STARTED}
     * @param amountPence the fee frozen onto the payment; null when there is none
     * @param nextUrl     where the citizen pays, only while the payment can still be paid
     * @param created     whether this call created the payment
     */
    public record PaymentView(CitizenPaymentState state, Integer amountPence, String nextUrl, boolean created) {

        @Override
        public String toString() {
            return "PaymentView[state=" + state + ", created=" + created + "]";
        }
    }

    /**
     * Starts the draft's payment, or answers the one it already has.
     *
     * @throws NotFoundError for another citizen's, an expired, a submitted or an unknown draft
     * @throws InvalidInputError when a payment would be created for a draft submit would refuse, naming its journey
     *     fields; nothing is claimed or sent
     * @throws CitizenPaymentUnavailableError when no fee, key or return page is configured, GOV.UK Pay cannot be asked,
     *     or another start for this draft is in flight
     */
    public PaymentView start(CitizenCaller caller, UUID draftId) {
        requireNoTransaction();
        String uid = caller.uid();
        final Draft draft = requireDraft(draftId, uid);
        requireGovUkPayChosen();

        payments.abandonStaleClaims(STALE_CLAIM_SECONDS);
        Optional<PaymentRow> latest = payments.latest(draftId, uid);
        if (latest.isPresent()) {
            PaymentRow row = latest.get();
            if (CitizenPaymentRepository.CREATING.equals(row.status())) {
                throw unavailable("another start for this draft is in flight");
            }
            GovUkPayment seen = fetch(row);
            if (seen.succeeded()) {
                return view(row, seen, false);
            }
            if (!seen.finished()) {
                if (seen.nextUrl() == null) {
                    throw unavailable("its payment is in progress with no payment page");
                }
                return view(row, seen, false);
            }
            // Only a payment known to have ended unpaid is replaced: finished with any other status is contradictory,
            // and replacing it could take the fee twice.
            if (!ENDED_UNPAID.contains(seen.status())) {
                throw unavailable("its payment is finished with a status that does not end it unpaid");
            }
        }
        // Only a create is checked: a paid draft must still reach submit, which reports any problem itself.
        CitizenApplicationCheck.patchOf(draft, json, evidence.heldFields(draftId, caller.uid()));
        // The fee and the return page are needed only to create: a paid or in-progress payment is answered without.
        final int fee = settings.feeAmountPence().orElseThrow(() -> unavailable("no fee is set"));
        if (!properties.returnUrlConfigured()) {
            throw unavailable("no return page is configured");
        }
        return create(caller, draftId, draft.revision(), fee);
    }

    /**
     * The draft's payment as GOV.UK Pay reports it now, recording the status it gives.
     *
     * @throws NotFoundError for another citizen's, an expired, a submitted or an unknown draft
     * @throws CitizenPaymentUnavailableError when no key is configured or GOV.UK Pay cannot be asked
     */
    public PaymentView status(CitizenCaller caller, UUID draftId) {
        requireNoTransaction();
        String uid = caller.uid();
        requireDraft(draftId, uid);
        requireGovUkPayChosen();
        Optional<PaymentRow> latest = payments.latest(draftId, uid);
        if (latest.isEmpty() || latest.get().govukPaymentId() == null) {
            return new PaymentView(CitizenPaymentState.NOT_STARTED, null, null, false);
        }
        PaymentRow row = latest.get();
        return view(row, fetch(row), false);
    }

    private PaymentView create(CitizenCaller caller, UUID draftId, int revision, int fee) {
        UUID id = UUID.randomUUID();
        String reference = newReference();
        if (!payments.claim(id, caller.uid(), draftId, revision, reference, fee)) {
            throw unavailable("the draft has gone or been saved since it was checked, or another start for it is in "
                + "flight or has created its payment");
        }
        GovUkPayment created;
        try {
            created = pay.create(new NewGovUkPayment(fee, reference, DESCRIPTION,
                properties.returnUrl() + "/" + draftId));
        } catch (GovUkPayUnavailable failure) {
            payments.abandon(id);
            throw unavailable("GOV.UK Pay's create failed: " + failure.getMessage());
        }
        if (!reference.equals(created.reference()) || created.amountPence() != fee) {
            payments.abandon(id);
            log.warn("GOV.UK Pay created payment {} with another reference or amount; it is left unpaid",
                GovUkPayment.lastFour(created.paymentId()));
            throw unavailable("GOV.UK Pay's created payment does not match");
        }
        try {
            Boolean bound = transaction.execute(status -> {
                if (!payments.bind(id, created.paymentId(), created.status().wire())) {
                    return false;
                }
                audit.record(AuditEntry.of(AuditAction.CITIZEN_PAYMENT_STARTED, AuditActor.citizen(caller.uid()),
                        CitizenDraftService.AUDIT_ENTITY, draftId.toString(), null)
                    .withFields(List.of(AuditEntry.AMOUNT_PENCE))
                    .withDetail(AuditEntry.AMOUNT_PENCE, Integer.toString(fee)), List.of());
                return true;
            });
            if (!Boolean.TRUE.equals(bound)) {
                throw new IllegalStateException("The payment's claim was no longer held");
            }
        } catch (RuntimeException failure) {
            log.warn("GOV.UK Pay payment {} was created but could not be recorded ({}); it is left unpaid",
                GovUkPayment.lastFour(created.paymentId()), failure.getClass().getSimpleName());
            abandonQuietly(id);
            throw new CitizenPaymentUnavailableError();
        }
        // Recorded whatever its status, because only GOV.UK Pay's later answer may show it ended unpaid; abandoning a
        // finished or page-less create here would let the next start take the fee a second time.
        if (created.finished() || created.nextUrl() == null) {
            log.warn("GOV.UK Pay created payment {} with no payment page; it is recorded and the start is refused",
                GovUkPayment.lastFour(created.paymentId()));
            throw unavailable("GOV.UK Pay's created payment has no payment page");
        }
        log.info("A citizen started payment {} for application {}", GovUkPayment.lastFour(created.paymentId()),
            draftId);
        return new PaymentView(CitizenPaymentState.of(created.status()), fee, created.nextUrl(), true);
    }

    /** Asks GOV.UK Pay about a created payment and records what it says. */
    private GovUkPayment fetch(PaymentRow row) {
        GovUkPayment seen;
        try {
            seen = pay.get(row.govukPaymentId());
        } catch (GovUkPayUnavailable failure) {
            throw unavailable("GOV.UK Pay's read failed: " + failure.getMessage());
        }
        if (!row.answeredBy(seen.paymentId(), seen.reference())) {
            throw unavailable("GOV.UK Pay answered for another payment");
        }
        payments.recordStatus(row.id(), seen.status().wire());
        return seen;
    }

    private static PaymentView view(PaymentRow row, GovUkPayment seen, boolean created) {
        return new PaymentView(CitizenPaymentState.of(seen.status()), row.amountPence(),
            seen.finished() ? null : seen.nextUrl(), created);
    }

    private Draft requireDraft(UUID draftId, String uid) {
        return drafts.find(draftId, uid).orElseThrow(() -> new NotFoundError(CitizenDraftService.NOT_FOUND));
    }

    private void abandonQuietly(UUID id) {
        try {
            payments.abandon(id);
        } catch (RuntimeException failure) {
            log.warn("A payment claim could not be abandoned ({}); it expires as stale",
                failure.getClass().getSimpleName());
        }
    }

    private static void requireNoTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A citizen's payment must be started or read outside any transaction");
        }
    }

    /**
     * {@code DP-} and 20 random hex digits: nothing of the citizen, the draft or the case.
     */
    static String newReference() {
        byte[] bytes = new byte[10];
        RANDOM.nextBytes(bytes);
        return "DP-" + HexFormat.of().formatHex(bytes);
    }

    /** Logs why, in fixed prose with no identifier, and gives the citizen the one fixed answer. */
    private static CitizenPaymentUnavailableError unavailable(String why) {
        log.warn("A citizen's payment could not be started or read: {}", why);
        return new CitizenPaymentUnavailableError();
    }
}
