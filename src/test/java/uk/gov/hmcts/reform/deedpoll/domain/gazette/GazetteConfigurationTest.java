package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import org.junit.jupiter.api.Test;
import uk.gov.hmcts.reform.deedpoll.notify.NotifyProperties;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GazetteConfigurationTest {
    private static final String TEMPLATE = "20000000-0000-0000-0000-000000000001";
    private static final String FOUR_SHEETS = "20000000-0000-0000-0000-000000000002";
    private static final String REPLY = "10000000-0000-0000-0000-000000000001";

    @Test
    void requiresEnabledKeyReplyRetentionAndTheSingleGazetteTemplate() {
        NotifyProperties complete = properties("synthetic", REPLY, 4, Map.of("gazette", TEMPLATE));
        assertThat(new GazetteConfiguration(complete, true).forBatch().templateId().toString())
            .isEqualTo(TEMPLATE);
        for (GazetteConfiguration config : List.of(new GazetteConfiguration(complete, false),
            new GazetteConfiguration(properties("", REPLY, 4, Map.of("gazette", TEMPLATE)), true),
            new GazetteConfiguration(properties("synthetic", "", 4, Map.of("gazette", TEMPLATE)), true),
            new GazetteConfiguration(properties("synthetic", REPLY, 0, Map.of("gazette", TEMPLATE)), true),
            new GazetteConfiguration(properties("synthetic", REPLY, 79, Map.of("gazette", TEMPLATE)), true),
            new GazetteConfiguration(properties("synthetic", REPLY, 4, Map.of("gazette", "1-1-1-1-1")), true))) {
            assertThatThrownBy(() -> config.forBatch()).isInstanceOfSatisfying(GazetteRefusal.class,
                error -> assertThat(error.code()).isEqualTo(GazetteRefusal.Code.GAZETTE_UNAVAILABLE));
        }
    }

    @Test
    void eachLayoutTakesItsOwnTemplateAndForBatchIsThreeSheet() {
        GazetteConfiguration config = new GazetteConfiguration(properties("synthetic", REPLY, 4,
            Map.of("gazette", TEMPLATE, "gazette-four-sheets", FOUR_SHEETS)), true);
        assertThat(config.forBatch().templateId().toString()).isEqualTo(TEMPLATE);
        assertThat(config.forLayout(GazetteLayout.THREE_SHEETS).templateId().toString()).isEqualTo(TEMPLATE);
        assertThat(config.forLayout(GazetteLayout.FOUR_SHEETS).templateId().toString()).isEqualTo(FOUR_SHEETS);
        assertThat(config.forLayout(GazetteLayout.FOUR_SHEETS).replyToId().toString()).isEqualTo(REPLY);
        assertThat(config.forLayout(GazetteLayout.FOUR_SHEETS).retentionWeeks()).isEqualTo(4);
    }

    @Test
    void anUnsetOrInvalidFourSheetTemplateRefusesOnlyTheFourSheetLayout() {
        for (Map<String, String> templates : List.of(Map.of("gazette", TEMPLATE),
            Map.of("gazette", TEMPLATE, "gazette-four-sheets", "DEED_POLL_PLACEHOLDER"),
            Map.of("gazette", TEMPLATE, "gazette-four-sheets", "1-1-1-1-1"))) {
            GazetteConfiguration config = new GazetteConfiguration(properties("synthetic", REPLY, 4, templates), true);
            assertThat(config.forBatch().templateId().toString()).isEqualTo(TEMPLATE);
            assertThat(config.forLayout(GazetteLayout.THREE_SHEETS).templateId().toString()).isEqualTo(TEMPLATE);
            assertThatThrownBy(() -> config.forLayout(GazetteLayout.FOUR_SHEETS))
                .as(templates.toString()).isInstanceOfSatisfying(GazetteRefusal.class,
                    error -> assertThat(error.code()).isEqualTo(GazetteRefusal.Code.GAZETTE_UNAVAILABLE));
        }
    }

    @Test
    void fourSheetTemplateAloneProvisionsNoNewBatch() {
        GazetteConfiguration config = new GazetteConfiguration(properties("synthetic", REPLY, 4,
            Map.of("gazette-four-sheets", FOUR_SHEETS)), true);
        assertThatThrownBy(config::forBatch).isInstanceOfSatisfying(GazetteRefusal.class,
            error -> assertThat(error.code()).isEqualTo(GazetteRefusal.Code.GAZETTE_UNAVAILABLE));
        assertThat(config.forLayout(GazetteLayout.FOUR_SHEETS).templateId().toString()).isEqualTo(FOUR_SHEETS);
        GazetteConfiguration disabled = new GazetteConfiguration(properties("synthetic", REPLY, 4,
            Map.of("gazette", TEMPLATE, "gazette-four-sheets", FOUR_SHEETS)), false);
        assertThatThrownBy(() -> disabled.forLayout(GazetteLayout.FOUR_SHEETS)).isInstanceOf(GazetteRefusal.class);
    }

    private static NotifyProperties properties(String key, String reply, Integer weeks, Map<String, String> templates) {
        return new NotifyProperties("https://notify.invalid", key, templates, reply, weeks);
    }
}
