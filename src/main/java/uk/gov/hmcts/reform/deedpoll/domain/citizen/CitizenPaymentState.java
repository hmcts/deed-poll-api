package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import com.fasterxml.jackson.annotation.JsonValue;
import uk.gov.hmcts.reform.deedpoll.govukpay.GovUkPayStatus;

import java.util.Locale;

/**
 * What a citizen's return page is told about their draft's payment: GOV.UK Pay's own {@code state.status}, or
 * {@link #NOT_STARTED} when the draft has no payment yet. Only {@link #SUCCESS} means the money was taken, and even
 * that is not evidence for a submit, which asks GOV.UK Pay again.
 */
public enum CitizenPaymentState {
    NOT_STARTED, CREATED, STARTED, SUBMITTED, CAPTURABLE, SUCCESS, FAILED, CANCELLED, ERROR, UNKNOWN;

    /** The value as published: lower case, as GOV.UK Pay writes its statuses. */
    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    static CitizenPaymentState of(GovUkPayStatus status) {
        return switch (status) {
            case CREATED -> CREATED;
            case STARTED -> STARTED;
            case SUBMITTED -> SUBMITTED;
            case CAPTURABLE -> CAPTURABLE;
            case SUCCESS -> SUCCESS;
            case FAILED -> FAILED;
            case CANCELLED -> CANCELLED;
            case ERROR -> ERROR;
            case UNKNOWN -> UNKNOWN;
        };
    }
}
