package uk.gov.hmcts.reform.deedpoll.domain.deedpoll;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import uk.gov.hmcts.reform.deedpoll.config.AbstractPostgresContainerTest;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.entity.DeedPoll;
import uk.gov.hmcts.reform.deedpoll.entity.enums.GazettePublication;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollRepository;
import uk.gov.hmcts.reform.deedpoll.repository.DeedPollWitnessRepository;
import uk.gov.hmcts.reform.deedpoll.repository.ReferenceCounterRepository;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The write path for the Gazette choice and its details, through the real create and update.
 *
 * <p>Codes: 1 display reference, 2 date of application, 5 to 7 the new forename, middle name and surname, 8 to 10 the
 * old ones, 11 marital status (adult only).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class GazetteChoiceWritePathTest extends AbstractPostgresContainerTest {
    private static final WriteContext CTX = new WriteContext(true, null, "caseworker-subject");
    private static final String RECEIVED = "2026-07-01T00:00:00.000Z";

    @Autowired
    private DeedPollService service;
    @Autowired
    private DeedPollRepository deedPolls;
    @Autowired
    private DeedPollWitnessRepository witnesses;
    @Autowired
    private ReferenceCounterRepository counters;
    @Autowired
    private JdbcTemplate jdbc;

    /** Parsed as the controller parses a body, so the choice carries its boolean as it does on the wire. */
    private static DeedPollPatch parsed(boolean create, Object... keysAndValues) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            values.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return create ? DeedPollSchemas.parseCreate(values) : DeedPollSchemas.parseUpdate(values);
    }

    @BeforeEach
    @AfterEach
    void clear() {
        witnesses.deleteAll();
        deedPolls.deleteAll();
        counters.deleteAll();
    }

    private String created(Object... keysAndValues) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("dateReceived", RECEIVED);
        for (int i = 0; i < keysAndValues.length; i += 2) {
            values.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return service.createDeedPoll(parsed(true, values.entrySet().stream()
            .flatMap(e -> java.util.stream.Stream.of(e.getKey(), e.getValue())).toArray())).deedPoll().getId();
    }

    private DeedPoll update(String id, Object... keysAndValues) {
        service.updateDeedPoll(id, parsed(false, keysAndValues), CTX);
        return deedPolls.findById(id).orElseThrow();
    }

    private static List<Integer> details(DeedPoll record) {
        return Arrays.asList(record.getGazetteDetails());
    }

    private static List<String> fieldsOf(InvalidInputError error) {
        return error.errors().stream().map(e -> e.field()).toList();
    }

    @Test
    @DisplayName("a patch that only ticks keeps the usable ticks and drops the ones the type's sheet lacks")
    void onlyTicksDropsWhatTheSheetLacks() {
        String id = created("type", "Minor", "gazettePublication", "Customise", "gazetteDetails", List.of(1, 7));

        // 11 is marital status, which a minor's sheet does not have.
        DeedPoll record = update(id, "gazetteDetails", List.of(7, 11, 1));

        assertThat(details(record)).containsExactly(1, 7);
        assertThat(record.isGazetteCustomised()).isTrue();
    }

    @Test
    @DisplayName("Customise with nothing ticked is a 400 on gazetteDetails, on create and on a patch")
    void customiseWithNothingTickedIsRefused() {
        assertThatThrownBy(() -> created("type", "Adult", "gazettePublication", "Customise"))
            .isInstanceOfSatisfying(InvalidInputError.class, e -> {
                assertThat(fieldsOf(e)).containsExactly("gazetteDetails");
                assertThat(e.errors().get(0).message()).isEqualTo(GazetteChoiceGate.NOTHING_TICKED);
            });
        String id = created("type", "Adult");
        assertThatThrownBy(() -> update(id, "gazettePublication", "Customise"))
            .isInstanceOfSatisfying(InvalidInputError.class, e -> assertThat(fieldsOf(e)).contains("gazetteDetails"));
        assertThat(deedPolls.findById(id).orElseThrow().isGazetteCustomised()).isFalse();
    }

    @Test
    @DisplayName("a patch that only changes the type is refused when nothing usable is left")
    void onlyChangingTheTypeIsRefusedWhenNothingUsableRemains() {
        // 11 (marital status) is an adult-only column.
        String id = created("type", "Adult", "gazettePublication", "Customise", "gazetteDetails", List.of(11));

        assertThatThrownBy(() -> update(id, "type", "Minor"))
            .isInstanceOfSatisfying(InvalidInputError.class, e -> assertThat(fieldsOf(e)).contains("gazetteDetails"));
        assertThat(deedPolls.findById(id).orElseThrow().getType().name()).isEqualTo("Adult");
    }

    @Test
    @DisplayName("a type change that leaves some tick keeps only the usable ones")
    void changingTheTypeKeepsTheUsableTicks() {
        String id = created("type", "Adult", "gazettePublication", "Customise", "gazetteDetails", List.of(1, 11));

        DeedPoll record = update(id, "type", "Minor");

        assertThat(details(record)).containsExactly(1);
    }

    @Test
    @DisplayName("a transgender minor's first-name ticks are dropped, and only first names ticked is refused")
    void transgenderMinorFirstNamesCannotBeTicked() {
        String id = created("type", "MinorTransgender", "gazettePublication", "Customise",
            "gazetteDetails", List.of(5, 7));

        assertThat(details(deedPolls.findById(id).orElseThrow())).containsExactly(7);
        assertThatThrownBy(() -> update(id, "gazetteDetails", List.of(5, 6, 8, 9)))
            .isInstanceOfSatisfying(InvalidInputError.class, e -> assertThat(fieldsOf(e)).contains("gazetteDetails"));
    }

    @Test
    @DisplayName("a patch that only changes the choice to Customise is judged on the stored details")
    void onlyChangingTheChoice() {
        String id = created("type", "Adult");
        assertThatThrownBy(() -> update(id, "gazettePublication", "Customise"))
            .isInstanceOf(InvalidInputError.class);

        // Publish clears details and Customise then has none: a stored list never outlives its choice.
        String other = created("type", "Adult", "gazettePublication", "Customise", "gazetteDetails", List.of(1));
        DeedPoll published = update(other, "gazettePublication", "Publish");
        assertThat(details(published)).isEmpty();
        assertThat(published.isGazetteCustomised()).isFalse();
        assertThat(published.isPublishToLondonGazette()).isTrue();
    }

    @Test
    @DisplayName("Do not publish, from the choice or from today's boolean alone, clears customisation and details")
    void doNotPublishClearsEverything() {
        for (Object[] patchPairs : new Object[][] {
            {"gazettePublication", "DoNotPublish"}, {"publishToLondonGazette", false}}) {
            String id = created("type", "Adult", "gazettePublication", "Customise", "gazetteDetails", List.of(1, 2),
                "dateNoticeSentToLondonGazette", "2026-07-10T00:00:00.000Z");

            DeedPoll record = update(id, patchPairs);

            assertThat(record.isPublishToLondonGazette()).isFalse();
            assertThat(record.isGazetteCustomised()).isFalse();
            assertThat(details(record)).isEmpty();
            assertThat(record.getDateNoticeSentToLondonGazette()).as(Arrays.toString(patchPairs)).isNull();
        }
    }

    @Test
    @DisplayName("publishing again by the boolean alone does not resurrect a customisation")
    void publishByTheBooleanAlone() {
        String id = created("type", "Adult", "gazettePublication", "Customise", "gazetteDetails", List.of(1));
        update(id, "publishToLondonGazette", false);

        DeedPoll record = update(id, "publishToLondonGazette", true);

        assertThat(GazettePublication.of(record.isPublishToLondonGazette(), record.isGazetteCustomised()))
            .isEqualTo(GazettePublication.Publish);
        assertThat(details(record)).isEmpty();
    }

    @Test
    @DisplayName("an option number no sheet column has is a 400 on gazetteDetails, whatever the choice")
    void unknownOptionNumbersAreRefused() {
        String id = created("type", "Adult");

        assertThatThrownBy(() -> update(id, "gazettePublication", "Customise", "gazetteDetails", List.of(1, 9999)))
            .isInstanceOfSatisfying(InvalidInputError.class, e -> {
                assertThat(fieldsOf(e)).containsExactly("gazetteDetails");
                assertThat(e.errors().get(0).message()).isEqualTo(GazetteChoiceGate.UNKNOWN_DETAIL);
            });
        assertThatThrownBy(() -> update(id, "gazetteDetails", List.of(0)))
            .isInstanceOfSatisfying(InvalidInputError.class, e -> assertThat(fieldsOf(e)).contains("gazetteDetails"));
        assertThat(deedPolls.findById(id).orElseThrow().isGazetteCustomised()).isFalse();
    }

    @Test
    @DisplayName("a stored tick for the removed Applicant Email option 27 is still accepted on a write")
    void removedEmailOptionIsStillAccepted() {
        String id = created("type", "Adult");

        update(id, "gazettePublication", "Customise", "gazetteDetails", List.of(5, 27));

        assertThat(deedPolls.findById(id).orElseThrow().isGazetteCustomised()).isTrue();
    }

    @Test
    @DisplayName("Customise with nothing ticked is refused even when the type has no sheet or is not yet known")
    void customiseWithNothingTickedIsRefusedWithoutAUsableType() {
        assertThatThrownBy(() -> created("gazettePublication", "Customise"))
            .isInstanceOfSatisfying(InvalidInputError.class,
                e -> assertThat(fieldsOf(e)).containsExactly("gazetteDetails"));
        assertThatThrownBy(() -> created("type", "DeedOfRelinquishment", "gazettePublication", "Customise"))
            .isInstanceOfSatisfying(InvalidInputError.class,
                e -> assertThat(fieldsOf(e)).containsExactly("gazetteDetails"));
        String id = created("type", "DeedOfRelinquishment");
        assertThatThrownBy(() -> update(id, "gazettePublication", "Customise", "gazetteDetails", List.of()))
            .isInstanceOfSatisfying(InvalidInputError.class, e -> assertThat(fieldsOf(e)).contains("gazetteDetails"));
    }

    @Test
    @DisplayName("a change of the choice and of the details is audited by field name")
    void changesAreAudited() {
        String id = created("type", "Adult");

        update(id, "gazettePublication", "Customise", "gazetteDetails", List.of(1, 2));
        update(id, "gazetteDetails", List.of(1));

        List<String> fields = jdbc.queryForList(
            "SELECT unnest(fields) FROM deedpoll_audit_event WHERE case_id = ?", String.class, id);
        assertThat(fields).contains("gazettePublication", "gazetteDetails");
        Integer values = jdbc.queryForObject(
            "SELECT count(*) FROM deedpoll_audit_event_value v JOIN deedpoll_audit_event e ON e.id = v.event_id "
                + "WHERE e.case_id = ? AND v.field = 'gazetteDetails'", Integer.class, id);
        assertThat(values).isPositive();
        List<String> recorded = jdbc.queryForList(
            "SELECT v.new_value FROM deedpoll_audit_event_value v JOIN deedpoll_audit_event e ON e.id = v.event_id "
                + "WHERE e.case_id = ? AND v.field = 'gazetteDetails' ORDER BY e.id", String.class, id);
        assertThat(recorded).contains("[1,2]", "[1]");
    }
}
