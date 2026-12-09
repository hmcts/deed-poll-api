package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.entity.AuditClock;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.notify.NotificationBackoff;
import uk.gov.hmcts.reform.deedpoll.notify.NotificationFailure;
import uk.gov.hmcts.reform.deedpoll.notify.NotifyProperties;
import uk.gov.hmcts.reform.deedpoll.notify.SendOutcome;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenConfirmationRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The citizen confirmation ledger's short database steps (plan 20261207, Task 4), each its own transaction, called
 * through the Spring proxy by {@link CitizenConfirmationDelivery} and never around the Notify call.
 *
 * <p>The Master ledger's rules, copied: a claim has an owner, a lease and a counted attempt; {@code Sending} is
 * committed before the one call; only a known temporary refusal returns a row to {@code Pending}; a row whose send
 * may have started is {@code Failed}, never sent again automatically (ADR-0007). Nothing here logs an address.
 *
 * <p><strong>Not a case note, on purpose.</strong> CLAUDE.md's one-note-per-email rule is for the case outbox's
 * correspondence; this email is the system's acknowledgement to the citizen, has no Email tab entry, and a case
 * created online starts with no timeline to keep in step with it.
 */
@Slf4j
@Service
public class CitizenConfirmationTransactions {

    /**
     * The key under {@code notify.templates}, and so {@code NOTIFY_TEMPLATE_CITIZEN_CONFIRMATION}.
     */
    public static final String TEMPLATE_KEY = "citizen-confirmation";

    private static final String PENDING = "Pending";
    private static final String SKIPPED = "Skipped";
    private static final String FAILED = "Failed";

    private final CitizenConfirmationRepository confirmations;
    private final DeedPollRepository cases;
    private final NotifyProperties notify;

    public CitizenConfirmationTransactions(CitizenConfirmationRepository confirmations, DeedPollRepository cases,
                                           NotifyProperties notify) {
        this.confirmations = confirmations;
        this.cases = cases;
        this.notify = notify;
    }

    /**
     * One claimed confirmation: identity and attempt only, with no entity and no address.
     */
    public record Claim(UUID id, UUID owner, int attempt, String deedPollId) {
    }

    /**
     * One confirmation, ready to send. Its {@link #toString} names nothing: the recipient is an applicant.
     */
    public record Content(String templateId, String recipient, Map<String, String> personalisation) {

        public Content {
            personalisation = Collections.unmodifiableMap(new LinkedHashMap<>(personalisation));
        }

        @Override
        public String toString() {
            return "CitizenConfirmationContent[redacted]";
        }
    }

    /**
     * Whether this environment can send it: a template id that is neither blank nor the placeholder.
     */
    public boolean isProvisioned() {
        String id = templateId();
        return !id.isBlank() && !NotifyProperties.UNPROVISIONED_TEMPLATE_ID.equals(id);
    }

    private String templateId() {
        return notify.templateId(TEMPLATE_KEY).trim();
    }

    /**
     * The case's one confirmation, inside the submit's own transaction so it commits with the case or not at all:
     * {@code Pending}, or {@code Skipped} when the template is unprovisioned, so provisioning it later never sends a
     * backlog.
     *
     * @return whether this call wrote the row, rather than finding it already there
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean enqueue(String deedPollId) {
        return confirmations.enqueue(UUID.randomUUID(), deedPollId, isProvisioned() ? PENDING : SKIPPED,
                                     AuditClock.now());
    }

    @Transactional(readOnly = true)
    public List<UUID> candidates(int limit) {
        return confirmations.claimable(AuditClock.now(), limit);
    }

    /**
     * {@code Sending} rows whose claim expired, as {@code Failed}: Notify may have the email.
     */
    @Transactional
    public int failAbandoned() {
        int failed = confirmations.failAbandoned(NotificationFailure.TECHNICAL.name(), AuditClock.now());
        if (failed > 0) {
            log.error("{} citizen confirmations were abandoned after their send started; investigate before any "
                      + "resend", failed);
        }
        return failed;
    }

    /**
     * Claims one row, or settles one that may not be claimed: a template unprovisioned since it was written is
     * {@code Skipped}, a row with its attempts used up is {@code Failed}.
     */
    @Transactional
    public Optional<Claim> claim(UUID id) {
        LocalDateTime now = AuditClock.now();
        CitizenConfirmationRepository.Row row = confirmations.lock(id).orElse(null);
        if (row == null || !PENDING.equals(row.state())
            || row.leaseUntil() != null && row.leaseUntil().isAfter(now)
            || row.nextAttemptAt() != null && row.nextAttemptAt().isAfter(now)) {
            return Optional.empty();
        }
        if (row.sendStartedAt() != null) {
            confirmations.fail(id, FAILED, NotificationFailure.TECHNICAL.name(), now);
            log.error("Citizen confirmation {} may have been sent already; investigate before any resend", id);
            return Optional.empty();
        }
        if (!isProvisioned()) {
            confirmations.fail(id, SKIPPED, null, now);
            log.info("Citizen confirmation {} skipped: template {} is not provisioned", id, TEMPLATE_KEY);
            return Optional.empty();
        }
        if (NotificationBackoff.exhausted(row.attempts())) {
            confirmations.fail(id, FAILED, NotificationFailure.TEMPORARY.name(), now);
            log.warn("Citizen confirmation {} failed: its claims expired {} times without a completed attempt", id,
                     row.attempts());
            return Optional.empty();
        }
        UUID owner = UUID.randomUUID();
        if (!confirmations.claim(id, owner, NotificationBackoff.leaseUntil(now))) {
            return Optional.empty();
        }
        return Optional.of(new Claim(id, owner, row.attempts() + 1, row.deedPollId()));
    }

    /**
     * The email, read now from the case: its correspondence address, display reference and new name.
     *
     * @return empty when the case is gone or fenced by a deletion request, or holds no address
     */
    @Transactional(readOnly = true)
    public Optional<Content> content(Claim claim) {
        DeedPoll found = cases.findById(claim.deedPollId()).orElse(null);
        if (found == null || found.getApplicantEmail() == null || found.getApplicantEmail().isBlank()
            || found.getDisplayReference() == null) {
            return Optional.empty();
        }
        Map<String, String> personalisation = new LinkedHashMap<>();
        personalisation.put("reference", found.getDisplayReference());
        String name = String.join(" ", nonBlank(found.getNewForename()), nonBlank(found.getNewMiddleName()),
                                  nonBlank(found.getNewSurname())).replaceAll("\\s+", " ").trim();
        if (!name.isEmpty()) {
            personalisation.put("applicant_name", name);
        }
        return Optional.of(new Content(templateId(), found.getApplicantEmail().trim(), personalisation));
    }

    private static String nonBlank(String value) {
        return value == null ? "" : value;
    }

    /**
     * Commits {@code Sending} for this claim, which is the authority to make the one call.
     */
    @Transactional
    public boolean startSend(Claim claim) {
        return confirmations.startSend(claim.id(), claim.owner(), claim.attempt(), AuditClock.now());
    }

    /**
     * Nothing can be sent for it (no case, no address), so nothing is.
     */
    @Transactional
    public void skip(Claim claim) {
        if (confirmations.settle(claim.id(), claim.owner(), claim.attempt(), SKIPPED, null, AuditClock.now())) {
            log.info("Citizen confirmation {} skipped: its case has no address to send to", claim.id());
        }
    }

    /**
     * Settles the attempt.
     *
     * @return whether Notify accepted it and the row says so
     */
    @Transactional
    public boolean complete(Claim claim, SendOutcome outcome) {
        LocalDateTime now = AuditClock.now();
        boolean settled;
        boolean sent = false;
        switch (outcome) {
            case SendOutcome.Sent accepted -> {
                settled = confirmations.sent(claim.id(), claim.owner(), claim.attempt(),
                                             accepted.providerNotificationId(), now);
                sent = settled;
            }
            case SendOutcome.Failed failed -> {
                NotificationFailure failure = failed.failure();
                if (failure.retryable() && !NotificationBackoff.exhausted(claim.attempt())) {
                    settled = confirmations.retryLater(claim.id(), claim.owner(), claim.attempt(), failure.name(),
                                                       NotificationBackoff.nextAttemptAt(now, claim.attempt()));
                    log.warn("Citizen confirmation {} will be tried again ({}, attempt {})", claim.id(), failure,
                             claim.attempt());
                } else {
                    settled = confirmations.settle(claim.id(), claim.owner(), claim.attempt(), FAILED,
                                                   failure.name(), now);
                    log.error("Citizen confirmation {} failed ({}, attempt {}); investigate before any resend",
                              claim.id(), failure, claim.attempt());
                }
            }
        }
        if (!settled) {
            log.error("Citizen confirmation {} attempt {} settlement rejected; investigate before any resend",
                      claim.id(), claim.attempt());
        }
        return sent;
    }
}
