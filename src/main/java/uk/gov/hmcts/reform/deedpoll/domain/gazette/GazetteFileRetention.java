package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** How long a sent batch's spreadsheets are kept for a resend: read once, and start-up fails outside 1 to 365 days. */
@Component
public class GazetteFileRetention {
    private final int days;

    public GazetteFileRetention(@Value("${deedpoll.gazette.file-retention-days:90}") int days) {
        if (days < 1 || days > 365) {
            throw new IllegalStateException("deedpoll.gazette.file-retention-days must be between 1 and 365");
        }
        this.days = days;
    }

    public int days() {
        return days;
    }

    /** The day the files are deleted, counted from the day the batch was sent. */
    public LocalDateTime expiryFrom(LocalDateTime sentAt) {
        return sentAt.plusDays(days);
    }
}
