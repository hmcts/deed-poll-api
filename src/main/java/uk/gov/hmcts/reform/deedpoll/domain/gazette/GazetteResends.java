package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Capability;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.entity.AuditClock;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteResendRepository;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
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

    public GazetteResends(GazetteRequestRepository requests, GazetteResendRepository resends,
                          GazetteConfiguration configuration, PlatformTransactionManager transactions) {
        this.requests = requests;
        this.resends = resends;
        this.configuration = configuration;
        this.transaction = new TransactionTemplate(transactions);
    }

    /**
     * Admits a resend of {@code batchId} to the saved recipient, whose revision the caller saw. Order, fixed: a
     * repeated key answers first (even if configuration or files have since changed), then the batch must exist and
     * be Sent, Gazette must be provisioned, no resend may be live, the files must be held, and the recipient must be
     * the one the caller saw. Only a fresh admission carries a claim.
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
            GazetteRequest batch = requests.read(batchId, true)
                .orElseThrow(() -> new NotFoundError("Gazette batch not found"));
            if (batch.state() != GazetteRequestState.Sent) {
                throw new GazetteRefusal(GazetteRefusal.Code.BATCH_NOT_SENT);
            }
            final GazetteDeliveryConfiguration frozen = Objects.requireNonNull(
                configuration.forGroups(batch.adultCount(), batch.minorCount()));
            if (resends.live(batchId)) {
                throw new GazetteRefusal(GazetteRefusal.Code.RESEND_IN_PROGRESS);
            }
            LocalDateTime now = AuditClock.now();
            int required = (batch.adultCount() > 0 ? 1 : 0) + (batch.minorCount() > 0 ? 1 : 0);
            if (resends.heldFiles(batchId, now) != required) {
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
