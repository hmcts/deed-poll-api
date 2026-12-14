package uk.gov.hmcts.reform.deedpoll.notify;

import lombok.extern.slf4j.Slf4j;
import uk.gov.service.notify.NotificationClient;
import uk.gov.service.notify.NotificationClientException;
import uk.gov.service.notify.SendEmailResponse;

import java.util.Map;
import java.util.UUID;

/**
 * The one Notify call a ledger-backed email makes, shared by {@link MasterEmailSender} and
 * {@link CitizenConfirmationSender} so the two cannot classify a refusal differently.
 *
 * <p>Only the row id, the verdict and the status are logged or returned: the recipient is a person's address and the
 * client's message carries Notify's response body, which may echo it.
 */
@Slf4j
final class LedgerEmailSend {

    private LedgerEmailSend() {
    }

    /**
     * Sends one email and classifies Notify's answer.
     *
     * @param label what the email is called in the log, such as "Master email"
     * @param reference the ledger row's id, which Notify keeps against the notification
     * @return what Notify answered. A {@link RuntimeException} from the client propagates: its outcome is unknown
     */
    static SendOutcome send(NotificationClient notify, String label, String templateId, String recipient,
                            Map<String, ?> personalisation, UUID reference) {
        try {
            SendEmailResponse accepted = notify.sendEmail(templateId, recipient, personalisation,
                                                          reference.toString());
            log.info("{} {} accepted by Notify as {} (template version {})", label, reference,
                     accepted.getNotificationId(), accepted.getTemplateVersion());
            return SendOutcome.sent(accepted.getNotificationId(), accepted.getTemplateVersion());
        } catch (NotificationClientException refused) {
            NotificationFailure verdict = NotificationFailure.classify(refused);
            log.warn("Notify would not send {} {} ({}, status {})", label, reference, verdict,
                     refused.getHttpResult());
            return SendOutcome.failed(verdict, "GOV.UK Notify refused the send with status "
                + refused.getHttpResult());
        }
    }
}
