package uk.gov.hmcts.reform.deedpoll.domain.gazette;

/** The saved Gazette recipient a resend would go to, and the revision a resend must name; the email may be null. */
public record GazetteResendRecipient(String recipientEmail, int recipientRevision) {
}
