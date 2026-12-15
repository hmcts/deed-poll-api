package uk.gov.hmcts.reform.deedpoll.domain.documents.deletion;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The budget, the per-call allowances and the sweep's bounds (plan 20261125-permanent-document-deletion, Task 4). */
class DocumentDeletionPropertiesTest {

    private static final Duration REQUEST_BUDGET = Duration.ofSeconds(20);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(8);
    private static final Duration CCD_ALLOWANCE = Duration.ofSeconds(15);
    private static final Duration SWEEP_INTERVAL = Duration.ofMinutes(1);
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration INITIAL_RETRY = Duration.ofMinutes(1);
    private static final Duration RETRY_CAP = Duration.ofHours(1);

    static DocumentDeletionProperties.Recovery recovery(Duration lease, int maxAttempts) {
        return new DocumentDeletionProperties.Recovery(true, SWEEP_INTERVAL, 10, lease, maxAttempts,
                                                       INITIAL_RETRY, RETRY_CAP);
    }

    static DocumentDeletionProperties defaults() {
        return new DocumentDeletionProperties(REQUEST_BUDGET, CONNECT_TIMEOUT, READ_TIMEOUT, CCD_ALLOWANCE,
                                              recovery(LEASE, 8));
    }

    @Test
    void theDefaultsHold() {
        DocumentDeletionProperties properties = defaults();
        assertThat(properties.cdamCallAllowance()).isEqualTo(Duration.ofSeconds(10));
    }

    @Test
    void theBudgetStaysInsideTheGateway() {
        Duration overBudget = Duration.ofSeconds(26);
        DocumentDeletionProperties.Recovery recovery = recovery(LEASE, 8);
        assertThatThrownBy(() -> new DocumentDeletionProperties(
            overBudget, CONNECT_TIMEOUT, READ_TIMEOUT, CCD_ALLOWANCE, recovery))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("request-budget");
    }

    @Test
    void oneCallMustFitTheBudget() {
        Duration budgetBelowCdamAllowance = Duration.ofSeconds(9);
        Duration ccdAllowance = Duration.ofSeconds(5);
        Duration budgetBelowCcdAllowance = Duration.ofSeconds(14);
        DocumentDeletionProperties.Recovery recovery = recovery(LEASE, 8);
        assertThatThrownBy(() -> new DocumentDeletionProperties(
            budgetBelowCdamAllowance, CONNECT_TIMEOUT, READ_TIMEOUT, ccdAllowance, recovery))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("allowance");
        assertThatThrownBy(() -> new DocumentDeletionProperties(
            budgetBelowCcdAllowance, CONNECT_TIMEOUT, READ_TIMEOUT, CCD_ALLOWANCE, recovery))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("allowance");
    }

    @Test
    void theLeaseOutlastsTheBudget() {
        DocumentDeletionProperties.Recovery shortLease = recovery(REQUEST_BUDGET, 8);
        assertThatThrownBy(() -> new DocumentDeletionProperties(
            REQUEST_BUDGET, CONNECT_TIMEOUT, READ_TIMEOUT, CCD_ALLOWANCE, shortLease))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("lease");
    }

    @Test
    void theSweepIsBounded() {
        assertThatThrownBy(() -> recovery(LEASE, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DocumentDeletionProperties.Recovery(
            true, SWEEP_INTERVAL, 0, LEASE, 8, INITIAL_RETRY, RETRY_CAP))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("batch-size");
        Duration retryDelayAboveCap = Duration.ofHours(2);
        assertThatThrownBy(() -> new DocumentDeletionProperties.Recovery(
            true, SWEEP_INTERVAL, 10, LEASE, 8, retryDelayAboveCap, RETRY_CAP))
            .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("retry-cap");
        assertThatThrownBy(() -> new DocumentDeletionProperties(
            REQUEST_BUDGET, CONNECT_TIMEOUT, READ_TIMEOUT, CCD_ALLOWANCE, null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theRetryDelayDoublesUpToItsCap() {
        DocumentDeletionProperties properties = defaults();
        assertThat(properties.retryDelay(1)).isEqualTo(Duration.ofMinutes(1));
        assertThat(properties.retryDelay(2)).isEqualTo(Duration.ofMinutes(2));
        assertThat(properties.retryDelay(3)).isEqualTo(Duration.ofMinutes(4));
        assertThat(properties.retryDelay(8)).isEqualTo(Duration.ofHours(1));
        assertThat(properties.retryDelay(1000)).isEqualTo(Duration.ofHours(1));
    }
}
