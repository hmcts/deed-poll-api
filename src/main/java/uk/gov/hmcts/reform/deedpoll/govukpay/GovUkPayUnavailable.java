package uk.gov.hmcts.reform.deedpoll.govukpay;

/**
 * GOV.UK Pay could not be asked, or its answer could not be read.
 *
 * <p><strong>The message is fixed prose</strong>, the HTTP status when there was one and, for a transport failure,
 * the failing exception's class name. The cause is deliberately not kept: a Spring client exception's message
 * carries the request URL, and a URL carries the payment id in full. No body, key or {@code next_url} is ever put
 * here.
 */
public class GovUkPayUnavailable extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final Integer status;

    GovUkPayUnavailable(String message, Integer status) {
        super(message);
        this.status = status;
    }

    /** The HTTP status GOV.UK Pay answered with, or null when it gave no readable answer. */
    public Integer status() {
        return status;
    }

    /** Whether GOV.UK Pay answered 404: this key's account holds no payment with that id. */
    public boolean notFound() {
        return status != null && status == 404;
    }
}
