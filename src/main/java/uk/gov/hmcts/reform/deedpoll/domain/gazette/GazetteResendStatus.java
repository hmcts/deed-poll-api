package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import java.time.LocalDateTime;
import java.util.UUID;

/** Public facts of one resend. No claim, owner, lease, file value or provider response. */
public record GazetteResendStatus(UUID resendId, GazetteRequestState state, LocalDateTime submittedAt,
                                  String submittedBy, String recipientEmail, LocalDateTime sentAt,
                                  GazetteBatchStatus.FailureCode failureCode) {
}
