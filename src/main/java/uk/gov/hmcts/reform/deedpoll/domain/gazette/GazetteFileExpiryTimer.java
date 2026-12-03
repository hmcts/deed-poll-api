package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@link GazetteFileExpiry#run} every {@code deedpoll.gazette.file-expiry.interval}. On unless
 * {@code GAZETTE_FILE_EXPIRY_ENABLED=false}; switching it off keeps files past their period, which no read serves.
 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "deedpoll.gazette.file-expiry.enabled", havingValue = "true", matchIfMissing = true)
public class GazetteFileExpiryTimer {
    private final GazetteFileExpiry expiry;

    public GazetteFileExpiryTimer(GazetteFileExpiry expiry) {
        this.expiry = expiry;
    }

    @Scheduled(fixedDelayString = "${deedpoll.gazette.file-expiry.interval:PT1H}",
        initialDelayString = "${deedpoll.gazette.file-expiry.interval:PT1H}")
    public void run() {
        expiry.run();
    }
}
