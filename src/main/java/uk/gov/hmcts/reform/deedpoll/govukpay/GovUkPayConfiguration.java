package uk.gov.hmcts.reform.deedpoll.govukpay;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The GOV.UK Pay client, always present: without a key it refuses every call before sending anything, so whether
 * payments are possible is {@link GovUkPayClient#configured()}, not whether a bean exists.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GovUkPayProperties.class)
public class GovUkPayConfiguration {

    @Bean
    GovUkPayClient govUkPayClient(GovUkPayProperties properties) {
        return new GovUkPayClient(properties);
    }
}
