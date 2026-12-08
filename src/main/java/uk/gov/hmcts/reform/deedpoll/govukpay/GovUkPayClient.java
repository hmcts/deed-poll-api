package uk.gov.hmcts.reform.deedpoll.govukpay;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings;
import org.springframework.boot.http.client.ClientHttpRequestFactorySettings.Redirects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * GOV.UK Pay's public API, the two calls this service makes: create a payment, and read one.
 *
 * <p><strong>Nothing here retries.</strong> A create sent twice can take two payments, so every send is the caller's
 * decision. The transport is the JDK's {@code HttpClient}, chosen explicitly rather than detected, because it never
 * re-sends a {@code POST} by itself; redirects are returned rather than followed, so the key is never sent to another
 * host and a 3xx is the non-answer it is.
 *
 * <p><strong>Only the fields {@link GovUkPayment} holds are read</strong>, from a tree rather than a bound type, so a
 * field GOV.UK Pay adds elsewhere cannot fail the read; a field this service decides on that is missing or of the
 * wrong type fails it, as {@link GovUkPayUnavailable}. A body is read up to {@link #MAX_BODY_BYTES} and never kept,
 * logged or quoted.
 *
 * <p>This class logs nothing. Its callers decide what a failure means, and log a payment id only as
 * {@link GovUkPayment#lastFour}.
 */
public class GovUkPayClient {

    /** Far above any payment's JSON, and small enough that a hostile answer cannot exhaust the heap. */
    static final int MAX_BODY_BYTES = 256 * 1024;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final GovUkPayProperties properties;
    private final RestClient restClient;

    public GovUkPayClient(GovUkPayProperties properties) {
        this.properties = properties;
        this.restClient = RestClient.builder()
            .requestFactory(ClientHttpRequestFactoryBuilder.jdk().build(ClientHttpRequestFactorySettings.defaults()
                .withTimeouts(properties.connectTimeout(), properties.readTimeout())
                .withRedirects(Redirects.DONT_FOLLOW)))
            .build();
    }

    /** Whether this environment has a key; without one, every call refuses before sending anything. */
    public boolean configured() {
        return properties.keyConfigured();
    }

    /**
     * {@code POST /v1/payments}. Sent once; never retried here.
     *
     * @throws GovUkPayUnavailable when no key is configured, GOV.UK Pay could not be reached, answered other than
     *                             2xx, or answered with a body that is not a payment
     */
    public GovUkPayment create(NewGovUkPayment payment) {
        requireKey();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", payment.amountPence());
        body.put("reference", payment.reference());
        body.put("description", payment.description());
        body.put("return_url", payment.returnUrl());
        byte[] json;
        try {
            json = JSON.writeValueAsBytes(body);
        } catch (IOException e) {
            throw new IllegalStateException("Could not write a GOV.UK Pay create body", e);
        }
        byte[] answer = exchange("create", restClient.post()
            .uri(properties.url() + "/v1/payments")
            .contentType(MediaType.APPLICATION_JSON)
            .body(json));
        return parse(answer);
    }

    /**
     * {@code GET /v1/payments/{paymentId}}.
     *
     * @throws GovUkPayUnavailable when no key is configured, GOV.UK Pay could not be reached, answered other than
     *                             2xx ({@link GovUkPayUnavailable#notFound()} for a 404), or answered with a body that
     *                             is not a payment
     */
    public GovUkPayment get(String paymentId) {
        requireKey();
        if (paymentId == null || paymentId.isBlank()) {
            throw new IllegalArgumentException("paymentId is required");
        }
        return parse(exchange("read", restClient.get()
            .uri(properties.url() + "/v1/payments/{paymentId}", paymentId)));
    }

    private void requireKey() {
        if (!configured()) {
            throw new GovUkPayUnavailable("No GOV.UK Pay key is configured", null);
        }
    }

    private byte[] exchange(String call, RestClient.RequestHeadersSpec<?> request) {
        try {
            return request
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.apiKey())
                .accept(MediaType.APPLICATION_JSON)
                .exchange((sent, response) -> body(call, response));
        } catch (RestClientException e) {
            throw new GovUkPayUnavailable("GOV.UK Pay " + call + " could not be completed ("
                + rootCause(e).getClass().getSimpleName() + ")", null, true);
        }
    }

    private static byte[] body(String call, ClientHttpResponse response) throws IOException {
        int status = response.getStatusCode().value();
        // Only 2xx is an answer: a redirect carrying a payment must not be read as one.
        if (status < 200 || status > 299) {
            throw new GovUkPayUnavailable("GOV.UK Pay " + call + " answered " + status, status);
        }
        try (InputStream stream = response.getBody()) {
            byte[] read = stream.readNBytes(MAX_BODY_BYTES + 1);
            if (read.length > MAX_BODY_BYTES) {
                throw new GovUkPayUnavailable("GOV.UK Pay " + call + " answered with an oversized body", status);
            }
            return read;
        }
    }

    private static Throwable rootCause(Throwable thrown) {
        Throwable cause = thrown;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause;
    }

    static GovUkPayment parse(byte[] body) {
        JsonNode payment;
        try {
            payment = body == null || body.length == 0 ? null : JSON.readTree(body);
        } catch (IOException e) {
            throw unreadable("is not JSON");
        }
        if (payment == null || !payment.isObject()) {
            throw unreadable("is not an object");
        }
        final String paymentId = requiredText(payment, "payment_id");
        JsonNode amount = payment.get("amount");
        if (amount == null || !amount.isIntegralNumber() || !amount.canConvertToLong() || amount.asLong() < 0) {
            throw unreadable("has no whole amount");
        }
        String reference = requiredText(payment, "reference");
        JsonNode state = payment.get("state");
        if (state == null || !state.isObject()) {
            throw unreadable("has no state");
        }
        String status = requiredText(state, "status");
        JsonNode finished = state.get("finished");
        if (finished == null || !finished.isBoolean()) {
            throw unreadable("has no state.finished");
        }
        return new GovUkPayment(paymentId, amount.asLong(), reference, GovUkPayStatus.fromWire(status),
            finished.asBoolean(), nextUrl(payment));
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw unreadable("has no " + field);
        }
        return value.asText();
    }

    /**
     * {@code _links.next_url.href}, which GOV.UK Pay gives only while the payment can still be paid. Present but not
     * an {@code https} URL fails the read, so a citizen is never sent anywhere else.
     */
    private static String nextUrl(JsonNode payment) {
        JsonNode next = payment.path("_links").path("next_url");
        if (next.isMissingNode() || next.isNull()) {
            return null;
        }
        JsonNode href = next.get("href");
        if (href == null || !href.isTextual() || !href.asText().startsWith("https://")) {
            throw unreadable("has an unusable next_url");
        }
        return href.asText();
    }

    private static GovUkPayUnavailable unreadable(String what) {
        return new GovUkPayUnavailable("GOV.UK Pay's answer " + what, null);
    }
}
