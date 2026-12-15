package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditActor;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntities;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditEntry;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditTrail;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Capability;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.notes.CreateNoteInput;
import uk.gov.hmcts.reform.deedpoll.domain.notes.NoteAuthor;
import uk.gov.hmcts.reform.deedpoll.domain.notes.NoteService;
import uk.gov.hmcts.reform.deedpoll.entity.AuditClock;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteResendRepository;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Resend of a Sent Gazette batch (ADR-0013): a new email with fresh download links to the same stored files.
 *
 * <p>Admission is one committed transaction under the batch's row lock. It writes only the resend's own row: never
 * the batch's row, its reservations, the V31 history or any case's date.
 */
@Service
public class GazetteResends {
    private static final long LEASE_MINUTES = 5;

    private final GazetteRequestRepository requests;
    private final GazetteResendRepository resends;
    private final GazetteConfiguration configuration;
    private final TransactionTemplate transaction;
    private final NoteService notes;
    private final AuditTrail audit;

    public GazetteResends(GazetteRequestRepository requests, GazetteResendRepository resends,
                          GazetteConfiguration configuration, PlatformTransactionManager transactions,
                          NoteService notes, AuditTrail audit) {
        this.notes = notes;
        this.audit = audit;
        this.requests = requests;
        this.resends = resends;
        this.configuration = configuration;
        this.transaction = new TransactionTemplate(transactions);
    }

    /**
     * Admits a resend of {@code batchId} to the saved recipient, whose revision the caller saw. Order, fixed: a
     * repeated key answers first (even if configuration or files have since changed), then the batch must exist and
     * be Sent, its stored kinds must form one layout, that layout's template must be provisioned (frozen on the resend
     * row), no resend may be live, the files must be held, and the recipient must be the one the caller saw. Only a
     * fresh admission carries a claim.
     */
    public Admission admit(CurrentUser caller, UUID batchId, UUID key, int recipientRevision) {
        caller.require(Capability.ACCESS_GAZETTE);
        String subject = caller.requireUserId();
        if (batchId == null || key == null || recipientRevision < 0) {
            throw new InvalidInputError("Invalid Gazette resend identity.");
        }
        String identity = identity(batchId, recipientRevision);
        return commit(() -> {
            resends.lockKey(key);
            GazetteResend existing = resends.byKey(key).orElse(null);
            if (existing != null) {
                if (!existing.payloadHash().equals(identity) || !existing.submittedById().equals(subject)) {
                    throw new GazetteRefusal(GazetteRefusal.Code.REQUEST_KEY_REUSED);
                }
                return new Admission(existing, null);
            }
            GazetteRequest batch = requests.read(batchId, true).orElse(null);
            if (batch == null) {
                if (requests.legacyBatch(batchId)) {
                    // Sent before the request ledger and file storage existed: no files were ever kept.
                    throw new GazetteRefusal(GazetteRefusal.Code.FILES_UNAVAILABLE);
                }
                throw new NotFoundError("Gazette batch not found");
            }
            if (batch.state() != GazetteRequestState.Sent) {
                throw new GazetteRefusal(GazetteRefusal.Code.BATCH_NOT_SENT);
            }
            // The stored kinds choose the template, never the caller: a four-sheet batch is resent as it was sent.
            // A batch sent before the four groups holds adult/minor files only, and a mix fits neither template;
            // either would be mislabelled, so both are refused before any configuration is read.
            Map<String, Integer> groups = requests.groupCounts(batchId);
            GazetteLayout layout = GazetteLayout.of(groups.keySet())
                .orElseThrow(() -> new GazetteRefusal(GazetteRefusal.Code.FILES_UNAVAILABLE));
            final GazetteDeliveryConfiguration frozen = Objects.requireNonNull(
                configuration.forLayout(layout));
            if (resends.live(batchId)) {
                throw new GazetteRefusal(GazetteRefusal.Code.RESEND_IN_PROGRESS);
            }
            LocalDateTime now = AuditClock.now();
            if (resends.heldFiles(batchId, now) != groups.size()) {
                throw new GazetteRefusal(GazetteRefusal.Code.FILES_UNAVAILABLE);
            }
            GazetteSettings settings = requests.lockSettings();
            if (settings.recipientEmail() == null) {
                throw new GazetteRefusal(GazetteRefusal.Code.RECIPIENT_NOT_CONFIGURED);
            }
            if (settings.revision() != recipientRevision) {
                throw new GazetteRefusal(GazetteRefusal.Code.RECIPIENT_CHANGED);
            }
            UUID owner = UUID.randomUUID();
            GazetteResend row = new GazetteResend(UUID.randomUUID(), batchId, key, identity, subject, caller.name(),
                now, settings.recipientEmail(), settings.revision(), frozen, owner, now.plusMinutes(LEASE_MINUTES),
                GazetteRequestState.Preparing, null, null, null);
            resends.insert(row);
            return new Admission(row, new ResendClaim(row.id(), owner));
        });
    }

    /** Commits send authority once, after the stored files are loaded and encoded; false if the claim is not live. */
    public boolean startSend(ResendClaim claim) {
        return commit(() -> {
            GazetteResend row = owned(claim);
            if (!active(row, GazetteRequestState.Preparing)) {
                return false;
            }
            resends.start(row.id(), AuditClock.now());
            return true;
        });
    }

    public boolean preparationFailed(ResendClaim claim) {
        return commit(() -> {
            GazetteResend row = owned(claim);
            if (!active(row, GazetteRequestState.Preparing)) {
                return false;
            }
            fail(row, GazetteRequestState.NotSent, "PREPARATION_FAILED");
            return true;
        });
    }

    /** Only the explicitly known refusal statuses prove a started send was not accepted. */
    public boolean providerRefused(ResendClaim claim, int status) {
        if (status != 400 && status != 403 && status != 429) {
            throw new IllegalArgumentException("This status does not prove Notify refused the email");
        }
        return commit(() -> {
            GazetteResend row = owned(claim);
            if (!active(row, GazetteRequestState.Sending)) {
                return false;
            }
            fail(row, GazetteRequestState.NotSent, "PROVIDER_REFUSED");
            return true;
        });
    }

    public boolean uncertain(ResendClaim claim) {
        return commit(() -> {
            GazetteResend row = owned(claim);
            if (!active(row, GazetteRequestState.Sending)) {
                return false;
            }
            fail(row, GazetteRequestState.Uncertain, "SEND_OUTCOME_UNKNOWN");
            return true;
        });
    }

    /**
     * Local acceptance settlement; never invokes the provider. Writes one case note and one audit event per case in
     * the batch, attributed to the resend's admitted submitter, in the settlement's own transaction. Never writes the
     * batch's row, reservations, history or any case's date.
     */
    public boolean sent(ResendClaim claim, UUID providerId, Integer version) {
        Objects.requireNonNull(providerId);
        if (version != null && version < 1) {
            throw new IllegalArgumentException("Invalid provider template version");
        }
        return commit(() -> {
            GazetteResend row = owned(claim);
            if (row == null) {
                return false;
            }
            if (row.providerNotificationId() != null && (!providerId.equals(row.providerNotificationId())
                || !Objects.equals(version, row.templateVersion()))) {
                throw new ConflictError("Conflicting Gazette provider receipt; investigate before any resend.");
            }
            if (row.state() == GazetteRequestState.Sent) {
                return true;
            }
            if (row.state() == GazetteRequestState.Sending && !row.leaseUntil().isAfter(AuditClock.now())) {
                fail(row, GazetteRequestState.Uncertain, "SEND_OUTCOME_UNKNOWN");
                resends.receipt(row.id(), providerId, version);
                return false;
            }
            if (row.state() == GazetteRequestState.Uncertain) {
                resends.receipt(row.id(), providerId, version);
                return false;
            }
            if (!active(row, GazetteRequestState.Sending)) {
                return false;
            }
            resends.receipt(row.id(), providerId, version);
            for (String id : requests.members(row.batchId())) {
                note(id, row, "London Gazette publication email resent.");
                audit.record(AuditEntry.of(AuditAction.GAZETTE_NOTICE_RESENT,
                                           new AuditActor(row.submittedById(), row.submittedByName(), false),
                                           AuditEntities.GAZETTE_REQUEST, row.batchId().toString(), id)
                                 .withDetail("batchId", row.batchId().toString()),
                             List.of());
            }
            resends.finish(row.id(), GazetteRequestState.Sent, null, AuditClock.now());
            return true;
        });
    }

    /** One idempotent recovery transition, with the lease rechecked under a row lock. Never calls a sender. */
    public boolean expire(UUID id) {
        return commit(() -> {
            GazetteResend row = resends.read(id, true).orElse(null);
            if (row == null || row.leaseUntil().isAfter(AuditClock.now())) {
                return false;
            }
            if (row.state() == GazetteRequestState.Preparing) {
                fail(row, GazetteRequestState.NotSent, "PRE_SEND_EXPIRED");
                return true;
            }
            if (row.state() == GazetteRequestState.Sending) {
                fail(row, GazetteRequestState.Uncertain, "SEND_OUTCOME_UNKNOWN");
                return true;
            }
            return false;
        });
    }

    private GazetteResend owned(ResendClaim claim) {
        GazetteResend row = resends.read(claim.resendId(), true).orElse(null);
        return row != null && row.owner().equals(claim.owner()) ? row : null;
    }

    private static boolean active(GazetteResend row, GazetteRequestState expected) {
        return row != null && row.state() == expected && row.leaseUntil().isAfter(AuditClock.now());
    }

    private void fail(GazetteResend row, GazetteRequestState state, String reason) {
        resends.finish(row.id(), state, reason, AuditClock.now());
        for (String id : requests.members(row.batchId())) {
            note(id, row, state == GazetteRequestState.Uncertain
                ? "London Gazette email outcome is uncertain. Investigate before any resend."
                : "London Gazette publication request was not sent.");
        }
    }

    private void note(String id, GazetteResend row, String text) {
        notes.createNote(id, new CreateNoteInput(text), NoteAuthor.user(row.submittedByName(), row.submittedById()));
    }

    /** Only a fresh admission grants the calling operation a claim; a repeated key never does. */
    public record Admission(GazetteResend resend, ResendClaim claim) {
        public Admission {
            Objects.requireNonNull(resend);
        }
    }

    public record ResendClaim(UUID resendId, UUID owner) {
        public ResendClaim {
            Objects.requireNonNull(resendId);
            Objects.requireNonNull(owner);
        }
    }

    private <T> T commit(Supplier<T> action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Gazette resend operations require their own committed transaction");
        }
        return transaction.execute(status -> action.get());
    }

    private static String identity(UUID batchId, int revision) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : new String[] {batchId.toString(), Integer.toString(revision)}) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
