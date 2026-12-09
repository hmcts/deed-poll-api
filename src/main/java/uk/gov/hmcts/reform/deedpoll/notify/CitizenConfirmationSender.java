package uk.gov.hmcts.reform.deedpoll.notify;

import org.springframework.stereotype.Service;
import uk.gov.service.notify.NotificationClient;

import java.util.Map;
import java.util.UUID;

/**
 * The one Notify call a citizen's confirmation email makes (plan 20261207, Task 4), classified by
 * {@link NotificationFailure} as {@link MasterEmailSender} classifies a Master's. In {@code notify} because nothing
 * outside this package may touch the client.
 *
 * <p>Only the row id, the verdict and the status are logged or returned: the recipient is an applicant's address and
 * the client's message carries Notify's response body, which may echo it.
 */
@Service
public class CitizenConfirmationSender {

    private final NotificationClient notify;

    public CitizenConfirmationSender(NotificationClient notify) {
        this.notify = notify;
    }

    /**
     * Sends one email, with no reply-to.
     *
     * @param reference the ledger row's id, which Notify keeps against the notification
     * @return what Notify answered. A {@link RuntimeException} from the client propagates: its outcome is unknown
     */
    public SendOutcome send(String templateId, String recipient, Map<String, ?> personalisation, UUID reference) {
        return LedgerEmailSend.send(notify, "Citizen confirmation", templateId, recipient, personalisation, reference);
    }
}
