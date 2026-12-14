package uk.gov.hmcts.reform.deedpoll.domain.deedpoll;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class OnlineCaseFieldsTest {

    private static final Map<String, Object> STORED = Map.of("feeReference", "pay-id-1", "newSurname", "Smith");

    private static DeedPollPatch patch(Map<String, Object> values) {
        return DeedPollPatch.of(values);
    }

    @Test
    @DisplayName("an online case lists feeReference as read-only; any other case lists nothing")
    void readOnlyByKindOfCase() {
        assertThat(OnlineCaseFields.readOnly(true)).containsExactly("feeReference");
        assertThat(OnlineCaseFields.readOnly(false)).isEmpty();
    }

    @Test
    @DisplayName("a different value or a null is a change; the stored value or no mention is not")
    void changesAreComparedWithTheStoredValue() {
        assertThat(OnlineCaseFields.changes(STORED, patch(Map.of("feeReference", "other"))))
            .singleElement().satisfies(error -> assertThat(error.field()).isEqualTo("feeReference"));
        Map<String, Object> cleared = new HashMap<>();
        cleared.put("feeReference", null);
        assertThat(OnlineCaseFields.changes(STORED, patch(cleared))).hasSize(1);

        assertThat(OnlineCaseFields.changes(STORED, patch(Map.of("feeReference", "pay-id-1")))).isEmpty();
        assertThat(OnlineCaseFields.changes(STORED, patch(Map.of("newSurname", "Jones")))).isEmpty();
    }

    @Test
    @DisplayName("over an empty Fee reference, null is no change, and a value or an empty string is a change")
    void anEarlierOnlineCaseWithNoFeeReference() {
        Map<String, Object> empty = new HashMap<>();
        empty.put("feeReference", null);
        Map<String, Object> cleared = new HashMap<>();
        cleared.put("feeReference", null);

        assertThat(OnlineCaseFields.changes(empty, patch(cleared))).isEmpty();
        assertThat(OnlineCaseFields.changes(empty, patch(Map.of("feeReference", "typed")))).hasSize(1);
        assertThat(OnlineCaseFields.changes(empty, patch(Map.of("feeReference", "")))).hasSize(1);
    }
}
