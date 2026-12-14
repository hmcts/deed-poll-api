package uk.gov.hmcts.reform.deedpoll.govukpay;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Set;

/**
 * Where GOV.UK Pay is, the key this service calls it with, how long a call may take, and where GOV.UK Pay sends the
 * citizen back to: {@code deedpoll.govuk-pay}.
 *
 * <p><strong>The key chooses the account.</strong> Sandbox and live share one URL; the environment's key (a sandbox
 * key outside prod, a live key in prod) is the only difference. An empty key is the default and means "not
 * configured": {@link GovUkPayClient#configured()} is false and the client sends nothing.
 *
 * <p><strong>The key is never printed.</strong> {@link #toString()} names whether one is present and nothing else,
 * because a record's generated {@code toString} would put it in any log line or failure message that printed this.
 *
 * <p>Unlike {@code IdamHttp}'s constants, the timeouts are properties, but bounded: start-up fails outside
 * {@link #MIN_TIMEOUT} to {@link #MAX_CONNECT_TIMEOUT}/{@link #MAX_READ_TIMEOUT}, so no environment can configure a
 * call that holds a citizen's request (and a Tomcat worker) indefinitely.
 *
 * @param url            the public API's base URL, without a trailing slash. {@code https}, or {@code http} to a
 *                       loopback host for a local stub, because the key travels as a bearer token
 * @param apiKey         the GOV.UK Pay API key, from the vault; empty when the environment has none
 * @param returnUrl      the citizen's return page in deed-poll-web, built into every payment by this service and never
 *                       taken from a request; empty when the environment has none
 * @param connectTimeout how long to wait for GOV.UK Pay to accept a connection
 * @param readTimeout    how long to wait for GOV.UK Pay to answer
 */
@ConfigurationProperties(prefix = "deedpoll.govuk-pay")
public record GovUkPayProperties(String url, String apiKey, String returnUrl, Duration connectTimeout,
                                 Duration readTimeout) {

    static final String DEFAULT_URL = "https://publicapi.payments.service.gov.uk";
    static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(10);
    static final Duration MIN_TIMEOUT = Duration.ofSeconds(1);
    static final Duration MAX_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    static final Duration MAX_READ_TIMEOUT = Duration.ofSeconds(30);

    /**
     * GOV.UK Pay's own limit on {@code return_url}, less room for the per-draft part this service appends.
     */
    static final int MAX_RETURN_URL_LENGTH = 1800;

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    public GovUkPayProperties {
        url = url == null || url.isBlank() ? DEFAULT_URL : withoutTrailingSlashes(url.trim());
        requireSafeUrl("deedpoll.govuk-pay.url", url);
        apiKey = apiKey == null ? "" : apiKey.trim();
        returnUrl = returnUrl == null ? "" : withoutTrailingSlashes(returnUrl.trim());
        if (!returnUrl.isEmpty()) {
            requireSafeUrl("deedpoll.govuk-pay.return-url", returnUrl);
            if (returnUrl.length() > MAX_RETURN_URL_LENGTH) {
                throw new IllegalArgumentException("deedpoll.govuk-pay.return-url must be at most "
                    + MAX_RETURN_URL_LENGTH + " characters");
            }
        }
        connectTimeout = bounded("deedpoll.govuk-pay.connect-timeout", connectTimeout, DEFAULT_CONNECT_TIMEOUT,
            MAX_CONNECT_TIMEOUT);
        readTimeout = bounded("deedpoll.govuk-pay.read-timeout", readTimeout, DEFAULT_READ_TIMEOUT,
            MAX_READ_TIMEOUT);
    }

    /** Whether this environment has a key at all. */
    public boolean keyConfigured() {
        return !apiKey.isEmpty();
    }

    /** Whether this environment has a return page to send citizens back to. */
    public boolean returnUrlConfigured() {
        return !returnUrl.isEmpty();
    }

    @Override
    public String toString() {
        return "GovUkPayProperties[url=" + url + ", apiKey=" + (keyConfigured() ? "(set)" : "(none)")
            + ", returnUrl=" + returnUrl + ", connectTimeout=" + connectTimeout + ", readTimeout=" + readTimeout
            + "]";
    }

    private static Duration bounded(String name, Duration value, Duration fallback, Duration max) {
        Duration chosen = value == null ? fallback : value;
        if (chosen.compareTo(MIN_TIMEOUT) < 0 || chosen.compareTo(max) > 0) {
            throw new IllegalArgumentException(name + " must be between " + MIN_TIMEOUT + " and " + max);
        }
        return chosen;
    }

    /**
     * An absolute URL with no credentials, query or fragment: {@code https}, or {@code http} to loopback only.
     */
    private static void requireSafeUrl(String name, String value) {
        URI uri;
        try {
            uri = new URI(value);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(name + " is not a URL");
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
            || uri.getRawFragment() != null) {
            throw new IllegalArgumentException(name + " must be an absolute URL with no credentials, query or "
                + "fragment");
        }
        boolean https = "https".equalsIgnoreCase(scheme);
        boolean loopbackHttp = "http".equalsIgnoreCase(scheme) && LOOPBACK.contains(host.toLowerCase());
        if (!https && !loopbackHttp) {
            throw new IllegalArgumentException(name + " must be https (http is allowed only to a loopback host)");
        }
    }

    private static String withoutTrailingSlashes(String value) {
        String stripped = value;
        while (stripped.endsWith("/")) {
            stripped = stripped.substring(0, stripped.length() - 1);
        }
        return stripped;
    }
}
