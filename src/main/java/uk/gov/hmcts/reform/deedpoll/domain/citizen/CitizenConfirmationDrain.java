package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The citizen confirmation ledger's drain on a timer, beside the drain each submit runs after it commits, so a
 * confirmation whose first send failed is still tried again. Racing them is safe: a row is claimed once.
 *
 * <p>Never throws into the scheduler: a failure is one WARN naming the exception class only.
 * {@code deedpoll.citizen.confirmation.drain-enabled=false} removes the bean, which is how the Postgres-backed
 * tests keep a timer off their fixtures.
 */
@Slf4j
@Component
@EnableScheduling
@ConditionalOnProperty(name = "deedpoll.citizen.confirmation.drain-enabled", havingValue = "true",
    matchIfMissing = true)
public class CitizenConfirmationDrain {

    private final CitizenConfirmationDelivery delivery;

    public CitizenConfirmationDrain(CitizenConfirmationDelivery delivery) {
        this.delivery = delivery;
    }

    @Scheduled(fixedDelayString = "${deedpoll.citizen.confirmation.drain-interval:PT1M}",
        initialDelayString = "${deedpoll.citizen.confirmation.drain-interval:PT1M}")
    public void run() {
        try {
            delivery.drain();
        } catch (RuntimeException failure) {
            log.warn("Citizen confirmation drain failed; the next run will try again ({})",
                     failure.getClass().getName());
        }
    }
}
