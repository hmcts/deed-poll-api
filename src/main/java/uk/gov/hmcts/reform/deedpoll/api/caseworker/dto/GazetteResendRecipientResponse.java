package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteResendRecipient;

public record GazetteResendRecipientResponse(
    @Schema(nullable = true, description = "The saved recipient a resend goes to, or null when none is saved.")
    String recipientEmail,
    @Schema(description = "The recipient revision to send back as recipientRevision when resending.")
    int recipientRevision) {
    public static GazetteResendRecipientResponse from(GazetteResendRecipient row) {
        return new GazetteResendRecipientResponse(row.recipientEmail(), row.recipientRevision());
    }
}
