package uk.gov.hmcts.reform.deedpoll.domain.mi;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CitizenTimingPropertiesTest {

    @Test
    @DisplayName("unset is 20")
    void unsetIsTwenty() {
        assertThat(new CitizenTimingProperties(null).minIntervals()).isEqualTo(20);
    }

    @Test
    @DisplayName("1 to 10000, and start-up fails outside that")
    void bounds() {
        assertThat(new CitizenTimingProperties(1).minIntervals()).isEqualTo(1);
        assertThat(new CitizenTimingProperties(10_000).minIntervals()).isEqualTo(10_000);
        assertThatThrownBy(() -> new CitizenTimingProperties(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CitizenTimingProperties(10_001)).isInstanceOf(IllegalArgumentException.class);
    }
}
