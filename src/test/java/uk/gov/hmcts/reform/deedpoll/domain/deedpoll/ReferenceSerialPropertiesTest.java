package uk.gov.hmcts.reform.deedpoll.domain.deedpoll;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReferenceSerialPropertiesTest {

    private final ApplicationContextRunner context = new ApplicationContextRunner()
        .withUserConfiguration(Binding.class);

    @Test
    @DisplayName("unset is Steve's floor, 50001")
    void unsetIsTheFloor() {
        assertThat(new ReferenceSerialProperties(null).referenceSerialFloor()).isEqualTo(50_001);
        context.run(started -> assertThat(started.getBean(ReferenceSerialProperties.class).referenceSerialFloor())
            .isEqualTo(50_001));
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 50_001, 99_999})
    @DisplayName("a floor the five-digit shape can carry binds as given")
    void inRangeBinds(int floor) {
        assertThat(new ReferenceSerialProperties(floor).referenceSerialFloor()).isEqualTo(floor);
        context.withPropertyValues("deedpoll.cases.reference-serial-floor=" + floor)
            .run(started -> assertThat(started.getBean(ReferenceSerialProperties.class).referenceSerialFloor())
                .isEqualTo(floor));
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 100_000})
    @DisplayName("a floor outside 1 to 99999 refuses to start")
    void outOfRangeRefusesToStart(int floor) {
        assertThatThrownBy(() -> new ReferenceSerialProperties(floor)).isInstanceOf(IllegalArgumentException.class);
        context.withPropertyValues("deedpoll.cases.reference-serial-floor=" + floor)
            .run(started -> assertThat(started).hasFailed()
                .getFailure().rootCause().hasMessageContaining("between 1 and 99999"));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ReferenceSerialProperties.class)
    static class Binding {
    }
}
