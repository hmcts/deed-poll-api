package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteBatchStatus;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteRequestState;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteResendStatus;

import java.time.LocalDateTime;
import java.util.UUID;

public record GazetteResendResponse(UUID resendId, GazetteRequestState state, LocalDateTime submittedAt,
                                    String submittedBy, String recipientEmail,
                                    @Schema(nullable = true) LocalDateTime sentAt,
                                    @Schema(nullable = true) GazetteBatchStatus.FailureCode failureCode) {
    public static GazetteResendResponse from(GazetteResendStatus row) {
        return new GazetteResendResponse(row.resendId(), row.state(), row.submittedAt(), row.submittedBy(),
            row.recipientEmail(), row.sentAt(), row.failureCode());
    }
}
