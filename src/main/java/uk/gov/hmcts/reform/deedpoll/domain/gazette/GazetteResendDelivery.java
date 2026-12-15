package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.entity.AuditClock;
import uk.gov.hmcts.reform.deedpoll.notify.GazetteNotify;
import uk.gov.hmcts.reform.deedpoll.notify.NotificationFailure;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteRequestRepository;
import uk.gov.hmcts.reform.deedpoll.repository.GazetteResendRepository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Delivers a resend's one email to the stored files (ADR-0013, ADR-0007). Only the admitting caller can prepare and
 * send; every repeat is a status lookup. The batch's own row, reservations, history and case dates are never written.
 */
@Slf4j
@Service
public class GazetteResendDelivery {
    private final GazetteResends resends;
    private final GazetteResendRepository rows;
    private final GazetteRequestRepository requests;
    private final GazetteNotify notify;

    public GazetteResendDelivery(GazetteResends resends, GazetteResendRepository rows,
                                 GazetteRequestRepository requests, GazetteNotify notify) {
        this.resends = resends;
        this.rows = rows;
        this.requests = requests;
        this.notify = notify;
    }

    /** Admits and, for a fresh admission only, delivers. Returns the resend's id. */
    public UUID submit(CurrentUser caller, UUID batchId, UUID key, int recipientRevision) {
        GazetteResends.Admission admission = resends.admit(caller, batchId, key, recipientRevision);
        if (admission.claim() != null) {
            deliver(admission.resend(), admission.claim());
        }
        return admission.resend().id();
    }

    private void deliver(GazetteResend resend, GazetteResends.ResendClaim claim) {
        GazetteRequest view;
        GazetteNotify.Prepared prepared;
        try {
            GazetteRequest batch = requests.read(resend.batchId(), false).orElseThrow();
            view = asRequest(resend, batch);
            List<GeneratedGazetteSpreadsheet> files = rows.storedFiles(resend.batchId(), AuditClock.now());
            Map<String, Integer> counts = requests.groupCounts(resend.batchId());
            // The same stored kinds admission read, so the same layout as the template frozen on the row.
            GazetteLayout layout = GazetteLayout.of(counts.keySet()).orElseThrow();
            prepared = notify.prepare(view, layout, files, counts);
        } catch (RuntimeException failed) {
            settle(resend.id(), () -> resends.preparationFailed(claim));
            return;
        }
        try {
            if (!resends.startSend(claim)) {
                settle(resend.id(), () -> resends.expire(resend.id()));
                return;
            }
        } catch (RuntimeException unknownCommit) {
            // Commit acknowledgement could have been lost. Never call Notify or erase possible send authority.
            log.warn("Gazette resend {} send authority was not confirmed; recovery required", resend.id());
            return;
        }
        GazetteNotify.Receipt receipt;
        try {
            receipt = notify.send(view, prepared);
        } catch (GazetteNotify.Failure failed) {
            // The number only, never Notify's body: see GazetteDelivery.
            log.warn("Gazette resend {} was not accepted by Notify: status {}", resend.id(), failed.status());
            settle(resend.id(), () -> {
                if (NotificationFailure.classify(failed.status()) == NotificationFailure.TECHNICAL) {
                    resends.uncertain(claim);
                } else {
                    resends.providerRefused(claim, failed.status());
                }
                resends.expire(resend.id());
            });
            return;
        } catch (RuntimeException unknown) {
            settle(resend.id(), () -> {
                resends.uncertain(claim);
                resends.expire(resend.id());
            });
            return;
        }
        try {
            resends.sent(claim, receipt.notificationId(), receipt.templateVersion());
        } catch (RuntimeException unknownCommit) {
            log.error("Gazette resend {} accepted receipt {} template version {}; settlement unconfirmed",
                resend.id(), receipt.notificationId(), receipt.templateVersion());
            settle(resend.id(), () -> {
                resends.uncertain(claim);
                resends.expire(resend.id());
                resends.sent(claim, receipt.notificationId(), receipt.templateVersion());
            });
        }
    }

    /** The transport reads a request-shaped view: the resend's recipient, frozen configuration and own id. */
    private static GazetteRequest asRequest(GazetteResend resend, GazetteRequest batch) {
        return new GazetteRequest(resend.id(), resend.requestId(), resend.payloadHash(), resend.submittedById(),
            resend.submittedByName(), resend.submittedAt(), resend.recipientEmail(), resend.recipientRevision(),
            batch.adultCount(), batch.minorCount(), resend.configuration(), resend.owner(), resend.leaseUntil(),
            resend.state(), resend.sendStartedAt(), resend.providerNotificationId(), resend.templateVersion());
    }

    private static void settle(UUID resend, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException unavailable) {
            log.warn("Gazette resend {} settlement unconfirmed; recovery required", resend);
        }
    }
}
