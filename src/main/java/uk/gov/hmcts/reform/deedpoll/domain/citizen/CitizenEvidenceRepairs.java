package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntities;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntry;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Capability;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenEvidenceRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenEvidenceRepository.Repairable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The staff retry of a citizen's evidence that needs attention (plan 20261214-citizen-5a, decision 8).
 *
 * <p><strong>Only what cannot send a file twice.</strong> A {@code NeedsAttention} row goes back to {@code Waiting},
 * its attempts reset, only when its document row is {@code Uploaded} or {@code AttachUncertain} (the bytes are in CDAM
 * and the attach event alone is sent again), its stage was never promoted ({@code Queued}), or it was promoted but its
 * upload never claimed ({@code UploadPending} with no send counted, so the job's first upload is still due), or it is
 * {@code Attached} with its stage {@code Promoting} and its read-back's tries used up (only the read-back runs again).
 * Anything else, an
 * uncertain or refused upload or bytes that read back different, is 409 {@code NEEDS_INVESTIGATION}: the CLAUDE.md rule
 * of at most two sends stands, and a person decides from {@code docs/CDAM-RECOVERY.md}.
 *
 * <p>Gated on {@link Capability#REPAIR_CCD}, before anything is read, as the CCD attempt repairs are. The move is one
 * conditional statement repeating the rule, in one short transaction with its {@code CITIZEN_EVIDENCE_RETRIED} event,
 * so two members of staff retrying at once make one move and the second is told why. Nothing here calls CCD or CDAM;
 * the attachment job does the rest. Logged with the row id only.
 */
@Service
public class CitizenEvidenceRepairs {

    private static final Logger LOG = LoggerFactory.getLogger(CitizenEvidenceRepairs.class);

    /** What an unknown id, one that is not an id, or one on a case being deleted is told. */
    static final String NOT_FOUND = "No citizen evidence was found with that id";

    private final CitizenEvidenceRepository queue;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;

    public CitizenEvidenceRepairs(CitizenEvidenceRepository queue, AuditTrail audit,
                                  PlatformTransactionManager transactions) {
        this.queue = queue;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactions);
    }

    /**
     * Sends a row that needs attention back to be attached again.
     *
     * @return the row as it now stands
     * @throws uk.gov.hmcts.reform.deedpoll.domain.ForbiddenError without {@code REPAIR_CCD}
     * @throws NotFoundError for an unknown id
     * @throws CitizenEvidenceRetryError if the row is not {@code NeedsAttention}, or is not safe to retry
     */
    public Repairable retry(String evidenceId, CurrentUser caller) {
        caller.require(Capability.REPAIR_CCD);
        caller.requireUserId();
        UUID id = parsed(evidenceId);
        Repairable before = queue.findRepairable(id).orElseThrow(() -> new NotFoundError(NOT_FOUND));
        refuseUnlessRetryable(before);
        boolean moved = Boolean.TRUE.equals(transaction.execute(status -> {
            if (!queue.retry(id)) {
                return false;
            }
            audit.record(AuditEntry.of(AuditAction.CITIZEN_EVIDENCE_RETRIED, AuditActor.of(caller),
                        AuditEntities.CITIZEN_EVIDENCE, id.toString(), before.caseId())
                    .withDetail("fromState", before.state())
                    .withDetail("toState", "Waiting")
                    .withDetail("outcome", before.outcome() == null ? "NONE" : before.outcome()),
                List.of());
            return true;
        }));
        if (!moved) {
            // Something moved the row, or its document, between the read and the write: answer as it now stands.
            Optional<Repairable> now = queue.findRepairable(id);
            refuseUnlessRetryable(now.orElseThrow(() -> new NotFoundError(NOT_FOUND)));
            throw new CitizenEvidenceRetryError(CitizenEvidenceRetryError.Code.NOT_NEEDING_ATTENTION);
        }
        LOG.info("Citizen evidence {} sent back to be attached again", id);
        return queue.findRepairable(id).orElseThrow(() -> new NotFoundError(NOT_FOUND));
    }

    private static void refuseUnlessRetryable(Repairable row) {
        if (!row.state().equals("NeedsAttention")) {
            LOG.info("Citizen evidence {}: retry refused (not needing attention)", row.id());
            throw new CitizenEvidenceRetryError(CitizenEvidenceRetryError.Code.NOT_NEEDING_ATTENTION);
        }
        if (!row.safeToRetry()) {
            LOG.info("Citizen evidence {}: retry refused (needs investigation)", row.id());
            throw new CitizenEvidenceRetryError(CitizenEvidenceRetryError.Code.NEEDS_INVESTIGATION);
        }
    }

    private static UUID parsed(String evidenceId) {
        try {
            return UUID.fromString(evidenceId);
        } catch (IllegalArgumentException | NullPointerException notAnId) {
            throw new NotFoundError(NOT_FOUND);
        }
    }
}
