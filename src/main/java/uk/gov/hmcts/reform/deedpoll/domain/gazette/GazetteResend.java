package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import java.time.LocalDateTime;
import java.util.UUID;

/** Internal projection of one resend of a Sent batch, never an HTTP DTO. Its delivery configuration is frozen. */
public record GazetteResend(
    UUID id, UUID batchId, UUID requestId, String payloadHash, String submittedById, String submittedByName,
    LocalDateTime submittedAt, String recipientEmail, int recipientRevision,
    GazetteDeliveryConfiguration configuration, UUID owner, LocalDateTime leaseUntil, GazetteRequestState state,
    LocalDateTime sendStartedAt, UUID providerNotificationId, Integer templateVersion) {
}
