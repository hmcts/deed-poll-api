package uk.gov.hmcts.reform.deedpoll.govukpay;

import java.util.Locale;

/**
 * A GOV.UK Pay payment's {@code state.status}, as its API documents them.
 *
 * <p>Only {@link #SUCCESS} means the money was taken. A status this service does not know reads as {@link #UNKNOWN}
 * rather than failing the read, so a value GOV.UK Pay adds later is never mistaken for success and never turns a
 * readable answer into an outage.
 */
public enum GovUkPayStatus {
    CREATED, STARTED, SUBMITTED, CAPTURABLE, SUCCESS, FAILED, CANCELLED, ERROR, UNKNOWN;

    /** The value as GOV.UK Pay writes it, and as this service stores it. */
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    static GovUkPayStatus fromWire(String value) {
        for (GovUkPayStatus status : values()) {
            if (status != UNKNOWN && status.wire().equals(value)) {
                return status;
            }
        }
        return UNKNOWN;
    }
}
