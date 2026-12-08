package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GazetteFileRetentionTest {
    @ParameterizedTest
    @ValueSource(ints = {Integer.MIN_VALUE, -1, 0, 366, 1000})
    void anOutOfRangeRetentionRefusesToStart(int days) {
        assertThatThrownBy(() -> new GazetteFileRetention(days)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theBoundsAreInclusiveAndCountedFromTheSendDay() {
        assertThat(new GazetteFileRetention(1).expiryFrom(LocalDateTime.of(2026, 12, 3, 10, 0)))
            .isEqualTo(LocalDateTime.of(2026, 12, 4, 10, 0));
        assertThat(new GazetteFileRetention(365).expiryFrom(LocalDateTime.of(2026, 12, 3, 10, 0)))
            .isEqualTo(LocalDateTime.of(2027, 12, 3, 10, 0));
        assertThat(new GazetteFileRetention(90).expiryFrom(LocalDateTime.of(2026, 12, 3, 10, 0)))
            .isEqualTo(LocalDateTime.of(2027, 3, 3, 10, 0));
    }
}
