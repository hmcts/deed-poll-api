package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntry;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.mi.StageTimings;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.settings.ProcessSettingsService;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayClient;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayUnavailable;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayment;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.DeleteOutcome;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Draft;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Summary;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenPaymentRepository.PaymentRow;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository.Listed;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A citizen's draft applications, every operation scoped to the caller's own {@code uid}.
 *
 * <p>Another citizen's id, an expired draft and an id that never existed are the same {@link NotFoundError}, in the
 * same words. Nothing here logs a {@code uid} or an answer.
 */
@Slf4j
@Service
public class CitizenDraftService {

    /** The words of every missing draft, so none can be told from another. */
    public static final String NOT_FOUND = "Application not found";

    /** The audit entity type of a draft; it has no case. */
    public static final String AUDIT_ENTITY = "CitizenApplication";

    /** A draft is kept at most this long from its creation, however often it is saved. */
    public static final int MAX_LIFETIME_DAYS = 90;

    private final CitizenApplicationRepository drafts;
    private final ObjectMapper json;
    private final ProcessSettingsService settings;
    private final AuditTrail audit;
    private final CitizenSubmissionRepository submissions;
    private final CitizenPaymentRepository payments;
    private final GovUkPayClient pay;
    private final TransactionTemplate transaction;
    private final TransactionTemplate snapshot;
    private final StageTimings timings;

    /** The words of a delete refused because the draft holds money. */
    public static final String HOLDS_PAYMENT = "This application has a payment and cannot be deleted";

    /** The stored statuses that end a payment unpaid: such a payment holds no money and is not asked about. */
    private static final Set<String> ENDED_UNPAID = Set.of("not_created", "failed", "cancelled", "error");

    public CitizenDraftService(CitizenApplicationRepository drafts, ObjectMapper json,
                               ProcessSettingsService settings, AuditTrail audit,
                               CitizenSubmissionRepository submissions, CitizenPaymentRepository payments,
                               GovUkPayClient pay, PlatformTransactionManager transactions,
                               StageTimings timings) {
        this.timings = timings;
        this.snapshot = new TransactionTemplate(transactions);
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        this.payments = payments;
        this.pay = pay;
        this.transaction = new TransactionTemplate(transactions);
        this.audit = audit;
        this.submissions = submissions;
        this.drafts = drafts;
        this.json = json;
        this.settings = settings;
    }

    /** A draft as read: its JSON columns parsed. */
    public record View(UUID id, JsonNode answers, JsonNode progress, JsonNode citizenship, int revision,
                       java.time.Instant createdAt, java.time.Instant updatedAt, java.time.Instant expiresAt) {
    }

    @Transactional
    public View create(CitizenCaller caller, JsonNode answers, JsonNode progress, JsonNode citizenship) {
        CitizenDraftSchemas.checkFields("answers", answers, false);
        CitizenDraftSchemas.checkSize("answers", answers);
        CitizenDraftSchemas.checkProgress(progress);
        checkCitizenship(citizenship);
        drafts.lockOwner(caller.uid());
        if (drafts.countLive(caller.uid()) >= CitizenApplicationRepository.MAX_DRAFTS) {
            throw new CitizenDraftConflictError(CitizenDraftRefusal.TOO_MANY_DRAFTS,
                "You already have the most saved applications you can keep. Delete one to start another.");
        }
        UUID id = drafts.insert(caller.uid(), text(answers), text(progress), nullable(citizenship),
            retentionDays());
        List<String> names = new java.util.ArrayList<>();
        answers.fieldNames().forEachRemaining(names::add);
        audit.record(AuditEntry.of(AuditAction.CITIZEN_DRAFT_CREATED, AuditActor.citizen(caller.uid()),
            AUDIT_ENTITY, id.toString(), null).withFields(names), List.of());
        return view(drafts.find(id, caller.uid()).orElseThrow());
    }

    /**
     * The caller's dashboard, newest first: their unsubmitted drafts, and with {@code includeSubmitted} also their
     * submitted applications whose case is live and unfenced (at most
     * {@link CitizenSubmissionRepository#MAX_LISTED}). One query per kind, in one repeatable-read snapshot, so a
     * submit committing between the two queries cannot list one application twice. The lines, and with them the
     * usual-step figures ({@link StageTimings}, which may run its own query), are built after that snapshot has
     * ended, so the figures' query never waits for a second connection while the list holds one.
     */
    public List<CitizenApplicationView> list(CitizenCaller caller, boolean includeSubmitted) {
        Listing listing = snapshot.execute(status -> new Listing(drafts.list(caller.uid()),
            includeSubmitted ? submissions.listed(caller.uid()) : List.of()));
        return CitizenApplications.merge(listing.drafts(), listing.submitted(), timings);
    }

    private record Listing(List<Summary> drafts, List<Listed> submitted) {
    }

    @Transactional(readOnly = true)
    public View get(CitizenCaller caller, UUID id) {
        return view(drafts.find(id, caller.uid()).orElseThrow(() -> new NotFoundError(NOT_FOUND)));
    }

    /**
     * Saves one page. Absent {@code answers} change nothing, a null value removes its field; absent
     * {@code progress} and {@code citizenship} are kept, and a null {@code citizenship} clears it.
     */
    @Transactional
    public View save(CitizenCaller caller, UUID id, Integer revision, JsonNode answers, JsonNode progress,
                     JsonNode citizenship) {
        if (revision == null) {
            throw new InvalidInputError("Invalid draft", List.of(new FieldError("revision", "revision is required")));
        }
        if (answers != null) {
            CitizenDraftSchemas.checkFields("answers", answers, true);
        }
        if (progress != null) {
            CitizenDraftSchemas.checkProgress(progress);
        }
        checkCitizenship(citizenship);
        Draft stored = drafts.findForUpdate(id, caller.uid()).orElseThrow(() -> new NotFoundError(NOT_FOUND));
        if (stored.revision() != revision) {
            throw new CitizenDraftConflictError(CitizenDraftRefusal.STALE_REVISION,
                "This application has changed since you opened it. Reload it and try again.");
        }
        ObjectNode merged = CitizenDraftSchemas.merge(json, parse(stored.answers()),
            answers == null ? json.createObjectNode() : answers);
        CitizenDraftSchemas.checkSize("answers", merged);
        String nextCitizenship = citizenship == null ? stored.citizenship() : nullable(citizenship);
        drafts.save(id, caller.uid(), text(merged), progress == null ? stored.progress() : text(progress),
            nextCitizenship, retentionDays(), MAX_LIFETIME_DAYS);
        return view(drafts.find(id, caller.uid()).orElseThrow());
    }

    /**
     * Deletes the caller's draft, unless it holds money (plan 20261214, decision 5): money taken never loses its
     * draft. Outside any transaction, because the draft's unfinished payment is first asked about at GOV.UK Pay, so a
     * payment that has since ended unpaid frees its draft. A read that fails, or no key, leaves the stored status, and
     * the delete is refused: never a delete on a failed read.
     *
     * @throws NotFoundError for another citizen's, an expired, a submitted or an unknown draft
     * @throws CitizenDraftConflictError {@code HOLDS_PAYMENT} when the draft is paid or its payment is not known to
     *     have ended unpaid; nothing changes and nothing is audited
     */
    public void delete(CitizenCaller caller, UUID id) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("A citizen's draft must be deleted outside any transaction");
        }
        String uid = caller.uid();
        if (drafts.find(id, uid).isEmpty()) {
            throw new NotFoundError(NOT_FOUND);
        }
        payments.abandonStaleClaims(CitizenPaymentService.STALE_CLAIM_SECONDS);
        payments.latest(id, uid).ifPresent(this::refresh);
        DeleteOutcome outcome = transaction.execute(status -> {
            DeleteOutcome deleted = drafts.deleteUnlessHoldsMoney(id, uid);
            if (deleted == DeleteOutcome.DELETED) {
                audit.record(AuditEntry.of(AuditAction.CITIZEN_DRAFT_DELETED, AuditActor.citizen(uid),
                    AUDIT_ENTITY, id.toString(), null), List.of());
            }
            return deleted;
        });
        switch (Optional.ofNullable(outcome).orElseThrow()) {
            case DELETED -> {
            }
            case HOLDS_MONEY -> throw new CitizenDraftConflictError(CitizenDraftRefusal.HOLDS_PAYMENT, HOLDS_PAYMENT);
            case NOT_FOUND -> throw new NotFoundError(NOT_FOUND);
        }
    }

    /**
     * Asks GOV.UK Pay once about a created payment not known to have ended unpaid, and records its status only when
     * the answer is for this payment, as {@link ExpiredDraftPayments} does. Never throws for the read.
     */
    private void refresh(PaymentRow row) {
        if (row.govukPaymentId() == null || ENDED_UNPAID.contains(row.status()) || !pay.configured()) {
            return;
        }
        try {
            GovUkPayment seen = pay.get(row.govukPaymentId());
            if (row.answeredBy(seen.paymentId(), seen.reference())) {
                payments.recordStatus(row.id(), seen.status().wire());
            } else {
                log.warn("GOV.UK Pay answered payment {} with another payment's id or reference",
                    GovUkPayment.lastFour(row.govukPaymentId()));
            }
        } catch (GovUkPayUnavailable failure) {
            log.warn("A draft's payment {} could not be read before its delete: {}",
                GovUkPayment.lastFour(row.govukPaymentId()), failure.getMessage());
        }
    }

    /** The Delivery Manager's setting as it is at this save; the repository caps the expiry at the lifetime. */
    int retentionDays() {
        return Math.toIntExact(settings.draftRetention().toDays());
    }

    private static void checkCitizenship(JsonNode citizenship) {
        if (citizenship != null && !citizenship.isNull()) {
            CitizenDraftSchemas.checkFields("citizenship", citizenship, false);
            CitizenDraftSchemas.checkSize("citizenship", citizenship);
        }
    }

    private View view(Draft draft) {
        return new View(draft.id(), parse(draft.answers()), parse(draft.progress()),
            draft.citizenship() == null ? NullNode.instance : parse(draft.citizenship()), draft.revision(),
            draft.createdAt(), draft.updatedAt(), draft.expiresAt());
    }

    private JsonNode parse(String text) {
        try {
            return json.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("A stored draft column is not JSON", e);
        }
    }

    private String text(JsonNode node) {
        return node.toString();
    }

    private String nullable(JsonNode node) {
        return node == null || node.isNull() ? null : node.toString();
    }
}
