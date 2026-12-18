package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.reform.deedpoll.notify.NotifyProperties;

import java.util.Objects;
import java.util.UUID;

/**
 * Admission and preview provisioning; disabled by default. Configuration is frozen before remote work.
 *
 * <p>Each {@link GazetteLayout} has its own template, keyed by {@link GazetteLayout#templateKey()} under
 * {@code notify.templates}: {@code gazette} for the three-sheet batches every admission makes, and
 * {@code gazette-four-sheets} only for resending a batch sent with four sheets. The four-sheet id is read only when
 * such a resend asks for it, so leaving it unset never stops a new batch.
 */
@Component
public class GazetteConfiguration {
    private final NotifyProperties notify;
    private final boolean enabled;

    public GazetteConfiguration(NotifyProperties notify,
                                @Value("${deedpoll.gazette.enabled:false}") boolean enabled) {
        this.notify = notify;
        this.enabled = enabled;
    }

    /** The three-sheet configuration, for every admission and preview. */
    public GazetteDeliveryConfiguration forBatch() {
        return forLayout(GazetteLayout.THREE_SHEETS);
    }

    /**
     * The configuration whose template labels {@code layout}'s files; refused as unavailable when not provisioned.
     */
    public GazetteDeliveryConfiguration forLayout(GazetteLayout layout) {
        Objects.requireNonNull(layout);
        if (!enabled || notify.apiKey().isBlank() || notify.retention().isEmpty()) {
            throw new GazetteRefusal(GazetteRefusal.Code.GAZETTE_UNAVAILABLE);
        }
        try {
            String template = notify.templateId(layout.templateKey());
            String replyTo = notify.emailReplyToId();
            UUID templateId = UUID.fromString(template);
            UUID replyId = UUID.fromString(replyTo);
            if (!templateId.toString().equalsIgnoreCase(template) || !replyId.toString().equalsIgnoreCase(replyTo)) {
                throw new IllegalArgumentException("Non-canonical configuration ID");
            }
            return new GazetteDeliveryConfiguration(templateId, replyId, notify.documentRetentionWeeks());
        } catch (IllegalArgumentException invalid) {
            throw new GazetteRefusal(GazetteRefusal.Code.GAZETTE_UNAVAILABLE);
        }
    }
}
