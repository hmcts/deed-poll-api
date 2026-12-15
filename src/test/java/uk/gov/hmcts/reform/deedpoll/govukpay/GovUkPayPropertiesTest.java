package uk.gov.hmcts.reform.deedpoll.govukpay;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GovUkPayPropertiesTest {

    private static final String KEY = "api_test_not-a-real-key-0123456789";

    private static GovUkPayProperties properties(String url, String key, String returnUrl) {
        return new GovUkPayProperties(url, key, returnUrl, null, null);
    }

    @Test
    @DisplayName("unset, it points at the public API with no key, no return URL and the default timeouts")
    void defaults() {
        GovUkPayProperties properties = properties(null, null, null);

        assertThat(properties.url()).isEqualTo("https://publicapi.payments.service.gov.uk");
        assertThat(properties.keyConfigured()).isFalse();
        assertThat(properties.returnUrlConfigured()).isFalse();
        assertThat(properties.connectTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(properties.readTimeout()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    @DisplayName("a blank key is no key")
    void blankKeyIsNoKey() {
        assertThat(properties(null, "   ", null).keyConfigured()).isFalse();
        assertThat(properties(null, KEY, null).keyConfigured()).isTrue();
    }

    @Test
    @DisplayName("toString never prints the key")
    void toStringNeverPrintsTheKey() {
        assertThat(properties(null, KEY, null).toString()).doesNotContain(KEY).contains("(set)");
        assertThat(properties(null, "", null).toString()).contains("(none)");
    }

    @Test
    @DisplayName("trailing slashes are dropped from both URLs")
    void trailingSlashesAreDropped() {
        GovUkPayProperties properties = properties("https://pay.example/", null, "https://web.example/return//");

        assertThat(properties.url()).isEqualTo("https://pay.example");
        assertThat(properties.returnUrl()).isEqualTo("https://web.example/return");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "http://publicapi.payments.service.gov.uk",
        "ftp://pay.example",
        "pay.example",
        "https://user:pass@pay.example",
        "https://pay.example?x=1",
        "https://pay.example#f",
        "not a url"
    })
    @DisplayName("a GOV.UK Pay URL the key could leak through fails start-up")
    void anUnsafeUrlFailsStartUp(String url) {
        assertThatThrownBy(() -> properties(url, KEY, null)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageNotContaining(KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://web.example/return", "https://web.example/return?next=https://evil.example",
        "/payment/return"})
    @DisplayName("a return URL that is not plain https fails start-up")
    void anUnsafeReturnUrlFailsStartUp(String returnUrl) {
        assertThatThrownBy(() -> properties(null, null, returnUrl)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a return URL too long to leave room for the draft's part fails start-up")
    void anOverlongReturnUrlFailsStartUp() {
        String returnUrl = "https://web.example/" + "a".repeat(GovUkPayProperties.MAX_RETURN_URL_LENGTH);

        assertThatThrownBy(() -> properties(null, null, returnUrl)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("http is allowed to loopback only, for a local stub")
    void loopbackHttpIsAllowed() {
        assertThat(properties("http://localhost:8080", KEY, "http://127.0.0.1:3000/return").url())
            .isEqualTo("http://localhost:8080");
    }

    @Test
    @DisplayName("a timeout outside its bounds fails start-up, so none can be configured away")
    void timeoutsAreBounded() {
        assertThatThrownBy(() -> new GovUkPayProperties(null, null, null, Duration.ZERO, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GovUkPayProperties(null, null, null, Duration.ofSeconds(11), null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GovUkPayProperties(null, null, null, null, Duration.ofMillis(999)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new GovUkPayProperties(null, null, null, null, Duration.ofSeconds(31)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(new GovUkPayProperties(null, null, null, Duration.ofSeconds(10), Duration.ofSeconds(30))
            .readTimeout()).isEqualTo(Duration.ofSeconds(30));
    }
}
