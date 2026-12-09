package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.ccd.CcdLinkOnCreate;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollPatch;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollService;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollValidation;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.OnlineCaseFields;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.ValidationInput;
import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.WriteContext;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.notify.NotificationOutbox;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Draft;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository.Payment;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository.Submission;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

/**
 * Turns a citizen's paid draft into a case (plan 20261207, phase 2d).
 *
 * <p><strong>The order is fixed</strong> (decision 14): the owner's unsubmitted draft; if there is none, a replay of an
 * earlier submission (the same reference, nothing re-verified, nothing created); the creation switch; the answers
 * mapped and the case checked complete, both refused 400 naming fields before any payment is asked about; the
 * {@link PaymentGate}; and then one transaction that locks the draft, rechecks it, creates the case through
 * {@link DeedPollService#createDeedPoll}, records the payment evidence, queues the confirmation email and marks the
 * draft submitted. The CCD link and
 * the outbox drain run after that commits, outside any transaction, and never change the answer.
 *
 * <p><strong>Nothing here may run inside a caller's transaction</strong>: the gate is remote and the link must see a
 * committed case. Nothing logs a uid, an answer, an address or a payment reference beyond its last four characters.
 */
@Slf4j
@Service
public class CitizenSubmitService {

    /** Confirmation rows drained on the submit's own thread; the timer takes the rest. */
    private static final int REQUEST_PATH_CONFIRMATIONS = 3;

    private static final ZoneId LONDON = ZoneId.of("Europe/London");

    private final CitizenApplicationRepository drafts;
    private final CitizenSubmissionRepository submissions;
    private final PaymentGate gate;
    private final DeedPollService deedPolls;
    private final DeedPollRepository cases;
    private final CcdLinkOnCreate ccdLink;
    private final NotificationOutbox outbox;
    private final CitizenConfirmationTransactions confirmations;
    private final CitizenConfirmationDelivery confirmationDelivery;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final boolean creationEnabled;

    public CitizenSubmitService(CitizenApplicationRepository drafts, CitizenSubmissionRepository submissions,
                                PaymentGate gate, DeedPollService deedPolls, DeedPollRepository cases,
                                CcdLinkOnCreate ccdLink,
                                NotificationOutbox outbox, CitizenConfirmationTransactions confirmations,
                                CitizenConfirmationDelivery confirmationDelivery, ObjectMapper json,
                                PlatformTransactionManager transactions,
                                @Value("${deedpoll.cases.creation-enabled:true}") boolean creationEnabled) {
        this.drafts = drafts;
        this.submissions = submissions;
        this.gate = gate;
        this.deedPolls = deedPolls;
        this.cases = cases;
        this.ccdLink = ccdLink;
        this.outbox = outbox;
        this.confirmations = confirmations;
        this.confirmationDelivery = confirmationDelivery;
        this.json = json;
        this.transaction = new TransactionTemplate(transactions);
        this.creationEnabled = creationEnabled;
    }

    /**
     * The answer to a submit: the case's reference, and whether this call created the case.
     *
     * @param reference the case's display reference, which is all the citizen is told
     * @param created false for a replay of an earlier submit of the same draft
     */
    public record Submitted(String reference, boolean created) {
    }

    private record Created(Submitted answer, String caseId) {
    }

    /**
     * Submits the caller's draft.
     *
     * @throws NotFoundError for another citizen's, an expired, an unknown or a never-submitted missing draft
     * @throws CitizenSubmitUnavailableError when creation is off or no payment gate is configured
     * @throws InvalidInputError naming the journey fields that are missing or invalid, before any payment is asked
     * @throws PaymentRefusedException when the gate finds no acceptable payment
     * @throws CitizenDraftConflictError {@code PAYMENT_ALREADY_USED}, or {@code STALE_REVISION} if the draft was saved
     *     while the payment was being checked
     */
    public Submitted submit(CitizenCaller caller, UUID draftId) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A citizen's submit must run outside any transaction");
        }
        String uid = caller.uid();
        Draft draft = drafts.find(draftId, uid).orElse(null);
        if (draft == null) {
            return replay(draftId, uid);
        }
        if (!creationEnabled) {
            throw new CitizenSubmitUnavailableError();
        }
        DeedPollPatch patch = checkedPatch(draft);

        VerifiedPayment payment = gate.verify(uid, draftId);

        Created created;
        try {
            created = transaction.execute(status -> persist(caller, draftId, draft, patch, payment));
        } catch (ConflictError refused) {
            if (DeedPollService.CREATION_DISABLED.equals(refused.getMessage())) {
                throw new CitizenSubmitUnavailableError();
            }
            throw refused;
        }
        if (created.answer().created()) {
            log.info("A citizen's application {} became case {} on payment …{}{}", draftId, created.caseId(),
                payment.lastFour(), payment.standIn() ? " (stand-in)" : "");
            afterCommit(created.caseId());
        }
        return created.answer();
    }

    /** The mapped patch, once the answers map and the case they make is complete. Field names only. */
    private DeedPollPatch checkedPatch(Draft draft) {
        JsonNode answers = parse(draft.answers());
        JsonNode citizenship = draft.citizenship() == null ? NullNode.instance : parse(draft.citizenship());
        DeedPollPatch patch = CitizenApplicationMapper.toPatch(answers, citizenship, LocalDate.now(LONDON));
        DeedPoll candidate = new DeedPoll();
        patch.copy().coerceDates().applyTo(candidate);
        List<FieldError> missing = DeedPollValidation.validate(ValidationInput.from(candidate));
        if (!missing.isEmpty()) {
            throw new InvalidInputError("The application is not complete", missing.stream()
                .map(error -> new FieldError(CitizenApplicationMapper.journeyField(error.field()), error.message()))
                .distinct().toList());
        }
        return patch;
    }

    private Created persist(CitizenCaller caller, UUID draftId, Draft seen, DeedPollPatch patch,
                            VerifiedPayment payment) {
        String uid = caller.uid();
        Draft locked = drafts.findForUpdate(draftId, uid).orElse(null);
        if (locked == null) {
            // Submitted by a request that held the lock first: this one is its replay.
            Submission earlier = submissions.find(draftId, uid).orElseThrow(
                () -> new NotFoundError(CitizenDraftService.NOT_FOUND));
            return new Created(new Submitted(earlier.reference(), false), earlier.deedPollId());
        }
        if (locked.revision() != seen.revision()) {
            throw new CitizenDraftConflictError(CitizenDraftRefusal.STALE_REVISION,
                "This application has changed since you opened it. Reload it and try again.");
        }
        if (submissions.paymentUsed(payment.reference())) {
            throw paymentUsed();
        }
        // The case's Fee reference is the payment id (GOV.UK Pay's own, not the merchant reference), written with
        // the create so the case is made in one write and one audit event (plan 20261209, decision 3).
        DeedPollPatch withFee = patch.copy().set(OnlineCaseFields.FEE_REFERENCE, payment.paymentId());
        DeedPoll created = deedPolls.createDeedPoll(withFee,
            new WriteContext(false, AuditActor.CITIZEN_NAME, uid)).deedPoll();
        // The submission row's foreign key reads the case through JDBC, so the insert must have reached the database.
        cases.flush();
        boolean recorded = submissions.insert(draftId, uid, created.getId(), created.getDisplayReference(),
            new Payment(payment.reference(), payment.amountPence(), payment.currency(), payment.takenAt(),
                payment.standIn()));
        if (!recorded) {
            throw paymentUsed();
        }
        // The confirmation commits with the case or not at all; it is sent only after this transaction commits.
        confirmations.enqueue(created.getId());
        drafts.markSubmitted(draftId, uid, created.getId());
        return new Created(new Submitted(created.getDisplayReference(), true), created.getId());
    }

    private Submitted replay(UUID draftId, String uid) {
        Submission earlier = submissions.find(draftId, uid)
            .orElseThrow(() -> new NotFoundError(CitizenDraftService.NOT_FOUND));
        return new Submitted(earlier.reference(), false);
    }

    private static CitizenDraftConflictError paymentUsed() {
        return new CitizenDraftConflictError(CitizenDraftRefusal.PAYMENT_ALREADY_USED,
            "This payment has already been used for another application.");
    }

    /** The CCD link and the outbox drain, best effort and never the submit's answer. */
    private void afterCommit(String caseId) {
        try {
            ccdLink.linkCreated(caseId);
        } catch (RuntimeException failure) {
            log.warn("A submitted case's CCD link was left to the timer: {}", failure.getClass().getSimpleName());
        }
        try {
            outbox.drain();
        } catch (RuntimeException failure) {
            log.warn("The outbox drain after a citizen's submit failed: {}", failure.getClass().getSimpleName());
        }
        try {
            confirmationDelivery.drain(REQUEST_PATH_CONFIRMATIONS);
        } catch (RuntimeException failure) {
            log.warn("The confirmation drain after a citizen's submit failed: {}",
                failure.getClass().getSimpleName());
        }
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A stored draft column is not JSON", e);
        }
    }
}
