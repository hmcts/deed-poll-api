package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The stand-in's recorded payments, in memory and per pod, keyed on a citizen and a draft so a recorded payment can be
 * read only for the draft it was recorded for. There is no free-text reference a tester can present for someone else's
 * draft: a payment is recorded for a (citizen, draft) pair through {@link #record}, which a test helper or a
 * stand-in-only setup path calls. The bean exists only while the stand-in property is true.
 */
@Component
@ConditionalOnProperty(name = "deedpoll.citizen.payment.stand-in", havingValue = "true")
public class StandInPayments {

    /** A payment as the stand-in's provider would have reported it. */
    public record Recorded(String reference, boolean successful, long amountPence, String currency, Instant takenAt) {
        public Recorded {
            Objects.requireNonNull(reference, "reference");
            Objects.requireNonNull(currency, "currency");
            Objects.requireNonNull(takenAt, "takenAt");
        }
    }

    private record Key(String citizenUid, UUID draftId) {
    }

    private final Map<Key, Recorded> payments = new ConcurrentHashMap<>();

    public void recordPayment(String citizenUid, UUID draftId, Recorded payment) {
        payments.put(new Key(Objects.requireNonNull(citizenUid), Objects.requireNonNull(draftId)), payment);
    }

    Recorded find(String citizenUid, UUID draftId) {
        return payments.get(new Key(citizenUid, draftId));
    }
}
