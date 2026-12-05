package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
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
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Durable primitives used by admission, one-shot delivery and recovery.
 * Fingerprints are verified and immutable generation inputs captured under the admission locks.
 */
@Service
public class GazetteRequestLedger {
    private final GazetteRequestRepository requests;
    private final DeedPollRepository cases;
    private final NoteService notes;
    private final GazetteConfiguration configuration;
    private final TransactionTemplate transaction;
    private final AuditTrail audit;
    private final GazetteFileRetention retention;

    public GazetteRequestLedger(GazetteRequestRepository requests, DeedPollRepository cases, NoteService notes,
                                PlatformTransactionManager transactions, GazetteConfiguration configuration,
                                AuditTrail audit, GazetteFileRetention retention) {
        this.retention = retention;
        this.requests = requests;
        this.cases = cases;
        this.notes = notes;
        this.configuration = configuration;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactions);
    }

    /**
     * Reserves a confirmed selection, rechecking its fingerprint under locks.
     * Only the originating operation receives immutable generation inputs and a claim.
     */
    public Reservation admit(CurrentUser caller, UUID key, List<String> selected, String fingerprint,
                             int recipientRevision) {
        caller.require(Capability.ACCESS_GAZETTE);
        String subject = caller.requireUserId();
        List<String> ids = GazetteSelection.ids(selected);
        if (key == null || fingerprint == null || fingerprint.isBlank() || fingerprint.length() > 512
            || recipientRevision < 0) {
            throw new InvalidInputError("Invalid Gazette request identity.");
        }
        String identity = identity(ids, fingerprint, recipientRevision);
        return commit(() -> {
            requests.lockKey(key);
            GazetteRequest existing = repeated(key, identity, subject);
            if (existing != null) {
                return new Reservation(existing, null, List.of());
            }
            GazetteSettings settings = requests.lockSettings();
            if (settings.recipientEmail() == null) {
                throw new GazetteRefusal(GazetteRefusal.Code.RECIPIENT_NOT_CONFIGURED);
            }
            if (settings.revision() != recipientRevision) {
                throw new GazetteRefusal(GazetteRefusal.Code.RECIPIENT_CHANGED);
            }
            List<DeedPoll> members = new ArrayList<>();
            for (String id : ids) {
                if (!requests.lockCase(id)) {
                    GazetteSelection.ready(id, null, false);
                }
                // Null when a deletion request fenced the case since the preview: the lock is native and sees the
                // row, the JPA read does not, and ready refuses it as not ready rather than as a 500.
                DeedPoll record = cases.findById(id).orElse(null);
                GazetteSelection.ready(id, record, requests.reserved(id));
                members.add(record);
            }
            // Under the case locks taken above, as a plain read: see GazetteRequestRepository.referred.
            Set<String> referred = requests.referred(members);
            List<GazetteInput> inputs = members.stream()
                .map(member -> GazetteInput.from(member, referred.contains(member.getId())))
                .sorted(GazettePreviews.order()).toList();
            GazetteConfirmation.verify(fingerprint, inputs);
            int adults = (int) inputs.stream().filter(input -> input.kind().equals("adult")).count();
            GazetteDeliveryConfiguration frozenConfiguration = Objects.requireNonNull(
                configuration.forGroups(adults, inputs.size() - adults));
            LocalDateTime now = AuditClock.now();
            GazetteRequest row = new GazetteRequest(UUID.randomUUID(), key, identity, subject, caller.name(), now,
                settings.recipientEmail(), settings.revision(), adults, members.size() - adults, frozenConfiguration,
                UUID.randomUUID(), now.plusMinutes(5), GazetteRequestState.Preparing, null, null, null);
            requests.insert(row, fingerprint);
            for (GazetteInput input : inputs) {
                requests.member(row.id(), input.caseId(), input.referenceNumber(), input.group().key());
                note(input.caseId(), row, "London Gazette publication request submitted.");
            }
            return new Reservation(row, new Claim(row.id(), row.owner()), inputs);
        });
    }

    /** Resolve retries even when configuration, eligibility or token expiry have since changed. */
    public Optional<GazetteRequest> repeat(CurrentUser caller, UUID key, List<String> selected,
                                         String fingerprint, int revision) {
        caller.require(Capability.ACCESS_GAZETTE);
        String subject = caller.requireUserId();
        List<String> ids = GazetteSelection.ids(selected);
        if (key == null || fingerprint == null || fingerprint.isBlank() || fingerprint.length() > 512 || revision < 0) {
            throw new InvalidInputError("Invalid Gazette request identity.");
        }
        return commit(() -> {
            requests.lockKey(key);
            return Optional.ofNullable(repeated(key, identity(ids, fingerprint, revision), subject));
        });
    }

    private GazetteRequest repeated(UUID key, String identity, String subject) {
        GazetteRequest row = requests.byKey(key).orElse(null);
        if (row != null && (!row.payloadHash().equals(identity) || !row.submittedById().equals(subject))) {
            throw new GazetteRefusal(GazetteRefusal.Code.REQUEST_KEY_REUSED);
        }
        if (row == null && requests.legacyKey(key)) {
            throw new GazetteRefusal(GazetteRefusal.Code.REQUEST_KEY_REUSED);
        }
        return row;
    }

    public GazetteRequest read(CurrentUser caller, UUID id) {
        caller.require(Capability.ACCESS_GAZETTE);
        return requests.read(id, false).orElseThrow(() -> new NotFoundError("Gazette request not found"));
    }

    /**
     * Commits send authority once, after every required file has been prepared. The files' bytes are stored in the
     * same transaction, so a batch that reaches Sending always has them and one that cannot store them never sends.
     */
    public boolean startSend(Claim claim, List<GeneratedGazetteSpreadsheet> files, String password) {
        if (files == null || files.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Missing Gazette files");
        }
        if (password == null || password.isBlank() || password.length() > 64) {
            // Never stored without its password, and never invented here: the batch is released, nothing is sent.
            throw new FilesNotStored();
        }
        List<GazetteFileEvidence> evidence = files.stream().map(GazetteFileEvidence::of).toList();
        return commit(() -> {
            GazetteRequest row = owned(claim);
            if (!active(row, GazetteRequestState.Preparing)) {
                return false;
            }
            requireFiles(evidence, requests.groupCounts(row.id()));
            LocalDateTime now = AuditClock.now();
            try {
                for (int index = 0; index < evidence.size(); index++) {
                    requests.file(row.id(), evidence.get(index));
                    requests.fileContent(row.id(), evidence.get(index).kind(), files.get(index).content(),
                        evidence.get(index).sha256(), retention.expiryFrom(now), password);
                }
            } catch (DataAccessException unstorable) {
                throw new FilesNotStored();
            }
            requests.start(row.id(), now);
            return true;
        });
    }

    /** The files could not be stored; the transaction rolled back, so nothing was sent and nothing can be. */
    public static final class FilesNotStored extends RuntimeException {
        FilesNotStored() {
            super("Gazette files could not be stored");
        }
    }

    public boolean preparationFailed(Claim claim) {
        return commit(() -> {
            GazetteRequest row = owned(claim);
            if (!active(row, GazetteRequestState.Preparing)) {
                return false;
            }
            fail(row, GazetteRequestState.NotSent, "PREPARATION_FAILED");
            return true;
        });
    }

    /** Only the existing explicitly known refusal statuses prove a started send was not accepted. */
    public boolean providerRefused(Claim claim, int status) {
        if (status != 400 && status != 403 && status != 429) {
            throw new IllegalArgumentException("This status does not prove Notify refused the email");
        }
        return commit(() -> {
            GazetteRequest row = owned(claim);
            if (!active(row, GazetteRequestState.Sending)) {
                return false;
            }
            fail(row, GazetteRequestState.NotSent, "PROVIDER_REFUSED");
            return true;
        });
    }

    public boolean uncertain(Claim claim) {
        return commit(() -> {
            GazetteRequest row = owned(claim);
            if (!active(row, GazetteRequestState.Sending)) {
                return false;
            }
            fail(row, GazetteRequestState.Uncertain, "SEND_OUTCOME_UNKNOWN");
            return true;
        });
    }

    /**
     * Local acceptance settlement only. This method never invokes the provider.
     *
     * <p>Settling as sent records one audit event per member case, attributed to the request's admitted submitter --
     * never to whichever worker settled it -- in the settlement's own transaction.
     */
    public boolean sent(Claim claim, UUID providerId, Integer version) {
        Objects.requireNonNull(providerId);
        if (version != null && version < 1) {
            throw new IllegalArgumentException("Invalid provider template version");
        }
        return commit(() -> {
            GazetteRequest row = owned(claim);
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
                requests.receipt(row.id(), providerId, version);
                return false;
            }
            if (row.state() == GazetteRequestState.Uncertain) {
                requests.receipt(row.id(), providerId, version);
                return false;
            }
            if (!active(row, GazetteRequestState.Sending)) {
                return false;
            }
            LocalDateTime now = AuditClock.now();
            requests.receipt(row.id(), providerId, version);
            requests.sentEvidence(row, now);
            for (String id : requests.members(row.id())) {
                note(id, row, "Notice of publication sent to the London Gazette.");
                audit.record(AuditEntry.of(AuditAction.GAZETTE_NOTICE_SENT,
                                           new AuditActor(row.submittedById(), row.submittedByName(), false),
                                           AuditEntities.GAZETTE_REQUEST, row.id().toString(), id)
                                 .withDetail("batchId", row.id().toString()),
                             List.of());
            }
            requests.finish(row.id(), GazetteRequestState.Sent, null, now);
            return true;
        });
    }

    /** One idempotent recovery transition, with the lease rechecked under a row lock. */
    public boolean expire(UUID id) {
        return commit(() -> {
            GazetteRequest row = requests.read(id, true).orElse(null);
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

    private GazetteRequest owned(Claim claim) {
        GazetteRequest row = requests.read(claim.batchId(), true).orElse(null);
        return row != null && row.owner().equals(claim.owner()) ? row : null;
    }

    private static boolean active(GazetteRequest row, GazetteRequestState expected) {
        return row != null && row.state() == expected && row.leaseUntil().isAfter(AuditClock.now());
    }

    private void fail(GazetteRequest row, GazetteRequestState state, String reason) {
        requests.finish(row.id(), state, reason, AuditClock.now());
        for (String id : requests.members(row.id())) {
            note(id, row, state == GazetteRequestState.Uncertain
                ? "London Gazette email outcome is uncertain. Investigate before any resend."
                : "London Gazette publication request was not sent.");
        }
    }

    private void note(String id, GazetteRequest row, String text) {
        notes.createNote(id, new CreateNoteInput(text), NoteAuthor.user(row.submittedByName(), row.submittedById()));
    }

    private <T> T commit(Supplier<T> action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Gazette ledger operations require their own committed transaction");
        }
        return transaction.execute(status -> action.get());
    }

    /** Exactly one file per non-empty group, each holding that group's members. */
    private static void requireFiles(List<GazetteFileEvidence> files, Map<String, Integer> groups) {
        if (files == null || files.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Missing Gazette file evidence");
        }
        if (files.size() != groups.size() || files.stream().map(GazetteFileEvidence::kind).distinct().count()
            != groups.size()) {
            throw new IllegalArgumentException("Prepare every required Gazette file exactly once");
        }
        for (GazetteFileEvidence file : files) {
            if (!Integer.valueOf(file.caseCount()).equals(groups.get(file.kind()))) {
                throw new IllegalArgumentException("Gazette file membership does not match the request");
            }
        }
    }

    private static String identity(List<String> ids, String fingerprint, int revision) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            List<String> values = new ArrayList<>(List.of(Integer.toString(revision), fingerprint));
            values.addAll(ids);
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public record Claim(UUID batchId, UUID owner) {
        public Claim {
            Objects.requireNonNull(batchId);
            Objects.requireNonNull(owner);
        }
    }

    /** Only a fresh reservation grants the calling operation a claim; a repeated key never does. */
    public record Reservation(GazetteRequest request, Claim claim, List<GazetteInput> inputs) {
        public Reservation {
            inputs = List.copyOf(inputs);
        }
    }
}
