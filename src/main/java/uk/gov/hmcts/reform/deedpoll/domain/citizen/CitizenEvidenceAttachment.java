package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.notes.CreateNoteInput;
import uk.gov.hmcts.reform.deedpoll.domain.notes.NoteService;
import uk.gov.hmcts.reform.deedpoll.domain.staging.OwnedStaging;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DocumentStorageState;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenEvidenceRepository;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenEvidenceRepository.Claimed;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenEvidenceRepository.DocumentRow;
import uk.gov.hmcts.reform.deedpoll.storage.CdamDocumentUploads;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * Attaches a submitted application's evidence to its case (plan 20261214-citizen-5a, decision 8): every pod, on a
 * timer, claims the queue's due rows ({@code deedpoll_citizen_evidence}) one at a time, at most {@code batch} a run,
 * and for each promotes its stage, sends and attaches the file, and reads it back.
 *
 * <p><strong>The outcome is read from the document row afterwards, never from an exception.</strong>
 * {@code Attached} and read back as the stage's own bytes is done. {@code Uploaded} or {@code AttachUncertain} has its
 * bytes in CDAM and lacks only the attach, which the next attempt resubmits alone
 * ({@link CdamDocumentUploads#attachQueued}). {@code Failed}, {@code UploadUncertain} (after its two sends: there is
 * never a third), {@code UploadPending} with an upload already counted (a worker that died mid-send), or bytes that
 * read back different, needs a person at once, with the payload kept.
 *
 * <p><strong>A run stops at its first temporary outcome</strong>, as the CCD linking sweep does, so an outage of CCD,
 * CDAM or the document store costs one file per run. A temporary outcome spends an attempt and waits
 * {@code retry-after} times the attempts so far, capped at {@code max-retry-after}; the {@code max-attempts}th is
 * {@code NeedsAttention}. A case not linked to CCD yet is not claimed at all, and spends nothing.
 *
 * <p><strong>{@code NeedsAttention} tells people</strong>: one WARN naming the queue row and its outcome code (the line
 * to alert on), after its commit, and one case note per case for the rows still owed one. The note and the rows'
 * {@code noted_at} stamp commit together, and every run writes the notes still owed, so a restart or a failed note
 * between the state change and the note only delays it. Nothing goes to the citizen.
 *
 * <p>Outside any caller transaction, and it never throws into the scheduler: a failure is one WARN naming the
 * exception class. It logs no uid, file name, token, byte or response body. The bean exists only while owned staging
 * is enabled.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "deedpoll.documents.staging.enabled", havingValue = "true")
public class CitizenEvidenceAttachment {

    private static final Logger LOG = LoggerFactory.getLogger(CitizenEvidenceAttachment.class);

    /**
     * The fixed outcome codes a {@code NeedsAttention} row records.
     */
    public enum Outcome {
        /** The store refused the file, or the attach was refused before anything reached the case. */
        STORAGE_FAILED,
        /** The upload's answer was lost after its sends, or a worker died while sending: never sent again. */
        UPLOAD_UNCERTAIN,
        /** The stored bytes are not the citizen's. */
        READ_BACK_MISMATCH,
        /** Temporary outcomes used up every attempt. */
        ATTEMPTS_EXHAUSTED,
        /** The stage or the document row is in a state the job does not resolve. */
        UNEXPECTED_STATE
    }

    /**
     * What one row's processing came to. {@code outcome} is set only for {@link Kind#NEEDS_ATTENTION}.
     */
    record Result(Kind kind, Outcome outcome) {
        enum Kind { ATTACHED, WAIT, TEMPORARY, NEEDS_ATTENTION }

        static final Result ATTACHED = new Result(Kind.ATTACHED, null);
        static final Result WAIT = new Result(Kind.WAIT, null);
        static final Result TEMPORARY = new Result(Kind.TEMPORARY, null);

        static Result needsAttention(Outcome outcome) {
            return new Result(Kind.NEEDS_ATTENTION, outcome);
        }
    }

    private final CitizenEvidenceRepository queue;
    private final OwnedStaging staging;
    private final CdamDocumentUploads uploads;
    private final NoteService notes;
    private final TransactionTemplate transaction;
    private final int batch;
    private final Duration retryAfter;
    private final Duration maxRetryAfter;
    private final int maxAttempts;
    private final Duration lease;

    public CitizenEvidenceAttachment(CitizenEvidenceRepository queue, OwnedStaging staging,
                                     CdamDocumentUploads uploads, NoteService notes,
                                     PlatformTransactionManager transactions,
                                     @Value("${deedpoll.citizen.evidence.attach-batch:25}") int batch,
                                     @Value("${deedpoll.citizen.evidence.retry-after:PT1M}") Duration retryAfter,
                                     @Value("${deedpoll.citizen.evidence.max-retry-after:PT1H}") Duration maxRetryAfter,
                                     @Value("${deedpoll.citizen.evidence.max-attempts:15}") int maxAttempts,
                                     @Value("${deedpoll.citizen.evidence.lease:PT10M}") Duration lease) {
        if (batch < 1 || maxAttempts < 1) {
            throw new IllegalArgumentException(
                "deedpoll.citizen.evidence.attach-batch and max-attempts must each be at least 1");
        }
        if (!positive(retryAfter) || !positive(maxRetryAfter) || !positive(lease)
            || maxRetryAfter.compareTo(retryAfter) < 0) {
            throw new IllegalArgumentException("deedpoll.citizen.evidence retry-after, max-retry-after and lease must "
                + "be positive, and max-retry-after at least retry-after");
        }
        this.queue = queue;
        this.staging = staging;
        this.uploads = uploads;
        this.notes = notes;
        this.transaction = new TransactionTemplate(transactions);
        this.batch = batch;
        this.retryAfter = retryAfter;
        this.maxRetryAfter = maxRetryAfter;
        this.maxAttempts = maxAttempts;
        this.lease = lease;
    }

    private static boolean positive(Duration duration) {
        return duration != null && !duration.isNegative() && !duration.isZero();
    }

    /**
     * How long a row waits after its {@code attempts}th temporary outcome: {@code retryAfter} times the attempts,
     * capped at {@code max}.
     */
    static Duration backOff(int attempts, Duration retryAfter, Duration max) {
        if (attempts >= max.dividedBy(retryAfter)) {
            return max;
        }
        Duration wait = retryAfter.multipliedBy(Math.max(1, attempts));
        return wait.compareTo(max) > 0 ? max : wait;
    }

    /** One run on the timer. Never throws into the scheduler. */
    @Scheduled(fixedDelayString = "${deedpoll.citizen.evidence.attach-interval:PT1M}",
        initialDelayString = "${deedpoll.citizen.evidence.attach-initial-delay:PT1M}")
    public void scheduled() {
        try {
            run();
        } catch (RuntimeException failure) {
            LOG.warn("The citizen evidence attachment run failed; the next run will try again ({})",
                failure.getClass().getName());
        }
    }

    /**
     * One run: claims and settles up to {@code batch} rows, stopping at the first temporary outcome, then writes the
     * note each case with a row that needs attention is still owed. Answers how many rows were attached.
     *
     * @throws IllegalStateException if called inside a transaction, where a claim and a remote call would share it
     */
    public int run() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("The citizen evidence job must run outside any caller transaction");
        }
        UUID worker = UUID.randomUUID();
        int attached = 0;
        try {
            for (int taken = 0; taken < batch; taken++) {
                Optional<Claimed> next = queue.claimNext(worker, lease);
                if (next.isEmpty()) {
                    break;
                }
                Claimed row = next.get();
                Result result = process(row);
                if (settle(row, worker, result)) {
                    attached++;
                }
                if (result.kind() == Result.Kind.TEMPORARY) {
                    break;
                }
            }
        } finally {
            noteOwedCases();
        }
        return attached;
    }

    private boolean settle(Claimed row, UUID worker, Result result) {
        switch (result.kind()) {
            case ATTACHED -> {
                if (queue.attached(row.id(), worker)) {
                    LOG.info("Citizen evidence {} attached to its case", row.id());
                    return true;
                }
                lost(row);
            }
            case WAIT -> {
                if (!queue.waitAgain(row.id(), worker, row.attempts(), retryAfter)) {
                    lost(row);
                }
            }
            case TEMPORARY -> {
                int attempts = row.attempts() + 1;
                if (attempts >= maxAttempts) {
                    needsAttention(row, worker, attempts, Outcome.ATTEMPTS_EXHAUSTED);
                } else if (queue.waitAgain(row.id(), worker, attempts, backOff(attempts, retryAfter, maxRetryAfter))) {
                    LOG.info("Citizen evidence {} will be tried again (attempt {})", row.id(), attempts);
                } else {
                    lost(row);
                }
            }
            case NEEDS_ATTENTION -> needsAttention(row, worker, row.attempts(), result.outcome());
            default -> throw new IllegalStateException("Unhandled outcome");
        }
        return false;
    }

    private void needsAttention(Claimed row, UUID worker, int attempts, Outcome outcome) {
        if (!queue.needsAttention(row.id(), worker, attempts, outcome.name())) {
            lost(row);
            return;
        }
        LOG.warn("Citizen evidence {} needs attention: {}", row.id(), outcome.name());
    }

    private static void lost(Claimed row) {
        LOG.info("Citizen evidence {} was no longer held by this worker; its outcome was not recorded", row.id());
    }

    /**
     * Writes the note every case with an owed row is owed, at most {@code batch} cases a run, each on its own.
     */
    private void noteOwedCases() {
        for (String caseId : queue.casesOwedANote(batch)) {
            try {
                transaction.executeWithoutResult(status -> {
                    int count = queue.markNoted(caseId);
                    if (count > 0) {
                        notes.createNote(caseId, new CreateNoteInput(noteText(count)));
                    }
                });
            } catch (RuntimeException failure) {
                LOG.warn("Could not note citizen evidence that needs attention on its case; the next run will try "
                    + "again ({})", failure.getClass().getName());
            }
        }
    }

    /** The note's words: a count, never a file name. */
    static String noteText(int count) {
        return count == 1
            ? "1 file the applicant uploaded could not be attached to this case automatically. "
                + "It is kept and can be retried."
            : count + " files the applicant uploaded could not be attached to this case automatically. "
                + "They are kept and can be retried.";
    }

    private Result process(Claimed row) {
        OwnedStaging.QueuedFile file;
        try {
            file = staging.reserveQueued(row.stageId());
        } catch (NotFoundError gone) {
            // The case was fenced after the claim (a stage or type fault is a conflict): nothing to do, nothing spent.
            return Result.WAIT;
        } catch (ConflictError notReady) {
            return Result.needsAttention(Outcome.UNEXPECTED_STATE);
        } catch (RuntimeException failure) {
            LOG.warn("Citizen evidence {} could not be reserved ({})", row.id(), failure.getClass().getName());
            return Result.TEMPORARY;
        }
        if (file.state().equals("Consumed")) {
            return Result.ATTACHED;
        }
        Optional<DocumentRow> before = queue.documentRow(file.caseId(), file.documentId());
        if (before.isEmpty()) {
            return Result.needsAttention(Outcome.UNEXPECTED_STATE);
        }
        try {
            DocumentRow document = before.get();
            if (document.state() == DocumentStorageState.UploadPending && document.uploadAttempts() == 0) {
                staging.uploadQueued(file);
            } else if (document.state() == DocumentStorageState.Uploaded
                || document.state() == DocumentStorageState.AttachUncertain) {
                uploads.attachQueued(file.caseId(), file.documentId());
            }
        } catch (RuntimeException failure) {
            LOG.info("Citizen evidence {} stopped ({}); deciding from its document row", row.id(),
                failure.getClass().getName());
        }
        Optional<DocumentRow> after = queue.documentRow(file.caseId(), file.documentId());
        if (after.isEmpty()) {
            return Result.needsAttention(Outcome.UNEXPECTED_STATE);
        }
        return decide(file, after.get());
    }

    private Result decide(OwnedStaging.QueuedFile file, DocumentRow document) {
        return switch (document.state()) {
            case Attached -> readBack(file);
            case Uploaded, AttachUncertain -> Result.TEMPORARY;
            case UploadPending -> document.uploadAttempts() == 0
                ? Result.TEMPORARY
                : Result.needsAttention(Outcome.UPLOAD_UNCERTAIN);
            case UploadUncertain -> Result.needsAttention(Outcome.UPLOAD_UNCERTAIN);
            case Failed -> Result.needsAttention(Outcome.STORAGE_FAILED);
            case Local -> Result.needsAttention(Outcome.UNEXPECTED_STATE);
        };
    }

    private Result readBack(OwnedStaging.QueuedFile file) {
        OwnedStaging.ReadBack answer;
        try {
            answer = staging.readBackQueued(file);
        } catch (ConflictError | NotFoundError changed) {
            // The document row moved on, or went, between the read and the consume: a person decides.
            return Result.needsAttention(Outcome.UNEXPECTED_STATE);
        } catch (RuntimeException failure) {
            LOG.warn("Citizen evidence {} could not be read back ({})", file.stageId(), failure.getClass().getName());
            return Result.TEMPORARY;
        }
        return switch (answer) {
            case CONSUMED -> Result.ATTACHED;
            case MISMATCH -> Result.needsAttention(Outcome.READ_BACK_MISMATCH);
            case UNREADABLE -> Result.TEMPORARY;
        };
    }
}
