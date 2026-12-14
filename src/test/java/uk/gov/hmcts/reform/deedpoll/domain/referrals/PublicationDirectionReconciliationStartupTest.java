package uk.gov.hmcts.reform.deedpoll.domain.referrals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PublicationDirectionReconciliationStartupTest {

    @Test
    @DisplayName("a failed reconciliation never stops the service starting; the per-transition recompute still runs")
    void failureDoesNotEscapeTheStartup() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jdbc.update(anyString())).thenThrow(new QueryTimeoutException("lock wait"));

        var reconciliation = new PublicationDirectionReconciliation(jdbc, transactions);

        assertThatCode(reconciliation::onReady).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a reconciliation that corrects nothing is quiet and does not throw")
    void nothingToCorrect() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(jdbc.update(anyString())).thenReturn(0);

        assertThatCode(new PublicationDirectionReconciliation(jdbc, transactions)::onReady).doesNotThrowAnyException();
    }
}
