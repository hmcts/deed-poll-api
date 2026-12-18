package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * {@link GuideContentRules}: decisions 2, 6 and 7 of plan 20261218-guidance-editing. Guide text here is synthetic or
 * the seed's.
 */
class GuideContentRulesTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static Map<String, Object> paragraph(String text) {
        return block("paragraph", "text", text);
    }

    private static Map<String, Object> block(Object... keysAndValues) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("kind", keysAndValues[0]);
        for (int i = 1; i < keysAndValues.length; i += 2) {
            block.put((String) keysAndValues[i], keysAndValues[i + 1]);
        }
        return block;
    }

    private static Map<String, Object> table(Object caption, List<?> head, List<?> rows) {
        Map<String, Object> table = block("table", "head", head, "rows", rows);
        if (caption != null) {
            table.put("caption", caption);
        }
        return table;
    }

    private static Map<String, Object> body(Object title, Object summary, List<?> blocks) {
        Map<String, Object> body = new HashMap<>();
        body.put("title", title);
        body.put("summary", summary);
        body.put("blocks", blocks);
        return body;
    }

    private static Map<String, Object> body(Map<String, Object> onlyBlock) {
        return body("A title", "A summary", List.of(onlyBlock));
    }

    private static GuideContent parse(Map<String, ?> body) {
        return GuideContentRules.parse(body, List.of());
    }

    private static List<FieldError> refusals(Map<String, ?> body, List<GuideBlock> current) {
        InvalidInputError error = catchThrowableOfType(InvalidInputError.class,
                                                       () -> GuideContentRules.parse(body, current));
        assertThat(error).as("refused").isNotNull();
        assertThat(error.getMessage()).isEqualTo(GuideContentRules.REFUSED);
        return error.errors();
    }

    private static List<FieldError> refusals(Map<String, ?> body) {
        return refusals(body, List.of());
    }

    private static List<String> repeat(String value, int times) {
        return Collections.nCopies(times, value);
    }

    @Test
    @DisplayName("Every block kind is accepted and parsed")
    void everyKind() {
        GuideContent content = parse(body("A title", "A summary", List.of(
            block("heading", "text", "A heading"),
            paragraph("A paragraph"),
            block("callout", "variant", "inset", "text", "An inset"),
            block("callout", "variant", "warning", "text", "A warning"),
            block("list", "items", List.of("One", "Two")),
            block("steps", "items", List.of("First")),
            table("A caption", List.of("Left", "Right"), List.of(List.of("a", "b"), List.of("c", "d"))),
            table(null, List.of("Only"), List.of(List.of("x"))))));

        assertThat(content.title()).isEqualTo("A title");
        assertThat(content.summary()).isEqualTo("A summary");
        assertThat(content.blocks()).extracting(GuideBlock::kind)
            .containsExactly("heading", "paragraph", "callout", "callout", "list", "steps", "table", "table");
        assertThat(content.blocks().get(0)).isInstanceOfSatisfying(
            GuideBlock.Heading.class, heading -> assertThat(heading.text()).isEqualTo("A heading"));
        assertThat(content.blocks().get(3)).isInstanceOfSatisfying(
            GuideBlock.Callout.class, callout -> assertThat(callout.variant()).isEqualTo(GuideBlock.Variant.WARNING));
        assertThat(content.blocks().get(4)).isInstanceOfSatisfying(
            GuideBlock.Bullets.class, list -> assertThat(list.items()).containsExactly("One", "Two"));
        assertThat(content.blocks().get(6)).isInstanceOfSatisfying(GuideBlock.Table.class, t -> {
            assertThat(t.caption()).isEqualTo("A caption");
            assertThat(t.head()).containsExactly("Left", "Right");
            assertThat(t.rows()).containsExactly(List.of("a", "b"), List.of("c", "d"));
        });
        assertThat(content.blocks().get(7)).isInstanceOfSatisfying(
            GuideBlock.Table.class, t -> assertThat(t.caption()).isNull());
        assertThat(content.blocks()).allSatisfy(block -> assertThat(block.aatOnly()).isFalse());
        assertThat(content.blocks()).extracting(GuideBlock::id).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("Every shipped guide passes the rules, and round-trips through its stored form")
    void shippedGuides() throws IOException {
        List<Map<String, Object>> guides;
        try (InputStream in = getClass().getResourceAsStream("/guidance/shipped-guides.json")) {
            guides = JSON.readValue(in, new TypeReference<>() {
            });
        }
        assertThat(guides).hasSize(20);
        for (Map<String, Object> guide : guides) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> blocks = (List<Map<String, Object>>) guide.get("blocks");
            List<Map<String, Object>> withoutAvailability = blocks.stream().map(stored -> {
                Map<String, Object> copy = new LinkedHashMap<>(stored);
                copy.remove("availability");
                return copy;
            }).toList();
            GuideContent content = parse(body(guide.get("title"), guide.get("summary"), withoutAvailability));

            assertThat(content.title()).isEqualTo(guide.get("title"));
            assertThat(content.blocks()).hasSameSizeAs(blocks);
            List<Map<String, Object>> stored = content.blocks().stream().map(GuideBlock::toStored).toList();
            for (int i = 0; i < blocks.size(); i++) {
                Map<String, Object> withoutId = new LinkedHashMap<>(stored.get(i));
                withoutId.remove("id");
                assertThat(withoutId).isEqualTo(withoutAvailability.get(i));
            }
            GuideContent read = GuideContentRules.fromStored(content.title(), content.summary(), stored);
            assertThat(read).isEqualTo(content);
        }
    }

    @Test
    @DisplayName("A stored mark is read back and written as availability aat-only")
    void storedAvailability() {
        UUID id = UUID.randomUUID();
        Map<String, Object> stored = Map.of("id", id.toString(), "kind", "paragraph",
                                            "availability", "aat-only", "text", "Only in AAT");

        GuideContent read = GuideContentRules.fromStored("A title", "A summary", List.of(stored));

        assertThat(read.blocks().get(0)).isEqualTo(new GuideBlock.Paragraph(id, true, "Only in AAT"));
        assertThat(read.blocks().get(0).toStored()).containsExactly(
            Map.entry("id", id.toString()), Map.entry("kind", "paragraph"),
            Map.entry("availability", "aat-only"), Map.entry("text", "Only in AAT"));
    }

    @Nested
    @DisplayName("Limits, at and over each bound")
    class Limits {

        static Stream<Arguments> lengths() {
            return Stream.of(
                Arguments.of("title", GuideContentRules.MAX_TITLE_LENGTH,
                             (Function<String, Map<String, Object>>) s ->
                                 body(s, "A summary", List.of(paragraph("Text")))),
                Arguments.of("summary", GuideContentRules.MAX_SUMMARY_LENGTH,
                             (Function<String, Map<String, Object>>) s ->
                                 body("A title", s, List.of(paragraph("Text")))),
                Arguments.of("blocks[0].text", GuideContentRules.MAX_TEXT_LENGTH,
                             (Function<String, Map<String, Object>>) s -> body(paragraph(s))),
                Arguments.of("blocks[0].text", GuideContentRules.MAX_TEXT_LENGTH,
                             (Function<String, Map<String, Object>>) s -> body(block("heading", "text", s))),
                Arguments.of("blocks[0].text", GuideContentRules.MAX_TEXT_LENGTH,
                             (Function<String, Map<String, Object>>) s ->
                                 body(block("callout", "variant", "inset", "text", s))),
                Arguments.of("blocks[0].caption", GuideContentRules.MAX_CAPTION_LENGTH,
                             (Function<String, Map<String, Object>>) s ->
                                 body(table(s, List.of("H"), List.of(List.of("c"))))),
                Arguments.of("blocks[0].items[1]", GuideContentRules.MAX_ITEM_LENGTH,
                             (Function<String, Map<String, Object>>) s ->
                                 body(block("list", "items", List.of("One", s)))),
                Arguments.of("blocks[0].items[0]", GuideContentRules.MAX_ITEM_LENGTH,
                             (Function<String, Map<String, Object>>) s ->
                                 body(block("steps", "items", List.of(s)))),
                Arguments.of("blocks[0].head[1]", GuideContentRules.MAX_ITEM_LENGTH,
                             (Function<String, Map<String, Object>>) s ->
                                 body(table(null, List.of("H", s), List.of(List.of("a", "b"))))),
                Arguments.of("blocks[0].rows[1][0]", GuideContentRules.MAX_ITEM_LENGTH,
                             (Function<String, Map<String, Object>>) s ->
                                 body(table(null, List.of("H"), List.of(List.of("a"), List.of(s)))))
            );
        }

        @ParameterizedTest(name = "{0} at most {1}")
        @MethodSource("lengths")
        void length(String path, int max, Function<String, Map<String, Object>> body) {
            parse(body.apply("x".repeat(max)));

            assertThat(refusals(body.apply("x".repeat(max + 1))))
                .containsExactly(new FieldError(path, "Must be at most " + max + " characters."));
        }

        @Test
        @DisplayName("A character outside the BMP counts once, as Postgres counts it")
        void codePoints() {
            parse(body(new String(Character.toChars(0x1F600)).repeat(GuideContentRules.MAX_TITLE_LENGTH), "A summary",
                       List.of(paragraph("Text"))));
        }

        static Stream<Arguments> counts() {
            return Stream.of(
                Arguments.of("blocks", GuideContentRules.MIN_BLOCKS, GuideContentRules.MAX_BLOCKS,
                             (Function<Integer, Map<String, Object>>) n ->
                                 body("A title", "A summary", repeat("Text", n).stream()
                                     .map(GuideContentRulesTest::paragraph).toList())),
                Arguments.of("blocks[0].items", GuideContentRules.MIN_ITEMS, GuideContentRules.MAX_ITEMS,
                             (Function<Integer, Map<String, Object>>) n ->
                                 body(block("list", "items", repeat("Item", n)))),
                Arguments.of("blocks[0].items", GuideContentRules.MIN_ITEMS, GuideContentRules.MAX_ITEMS,
                             (Function<Integer, Map<String, Object>>) n ->
                                 body(block("steps", "items", repeat("Step", n)))),
                Arguments.of("blocks[0].head", GuideContentRules.MIN_COLUMNS, GuideContentRules.MAX_COLUMNS,
                             (Function<Integer, Map<String, Object>>) n ->
                                 body(table(null, repeat("H", n), List.of(repeat("c", n))))),
                Arguments.of("blocks[0].rows", GuideContentRules.MIN_ROWS, GuideContentRules.MAX_ROWS,
                             (Function<Integer, Map<String, Object>>) n ->
                                 body(table(null, List.of("H"), repeat("c", n).stream().map(List::of).toList())))
            );
        }

        @ParameterizedTest(name = "{0} from {1} to {2}")
        @MethodSource("counts")
        void count(String path, int min, int max, Function<Integer, Map<String, Object>> body) {
            parse(body.apply(min));
            parse(body.apply(max));

            assertThat(refusals(body.apply(max + 1))).extracting(FieldError::field).contains(path);
            assertThat(refusals(body.apply(min - 1))).extracting(FieldError::field).contains(path);
        }

        @Test
        @DisplayName("The published limits are the plan's")
        void constants() {
            assertThat(List.of(GuideContentRules.MAX_TITLE_LENGTH, GuideContentRules.MAX_SUMMARY_LENGTH,
                               GuideContentRules.MAX_TEXT_LENGTH, GuideContentRules.MAX_CAPTION_LENGTH,
                               GuideContentRules.MAX_ITEM_LENGTH, GuideContentRules.MAX_BLOCKS,
                               GuideContentRules.MAX_ITEMS, GuideContentRules.MAX_COLUMNS,
                               GuideContentRules.MAX_ROWS))
                .containsExactly(150, 300, 2000, 200, 500, 60, 30, 6, 30);
        }
    }

    @Nested
    @DisplayName("Text rules, on every kind of path")
    class TextRules {

        static Stream<Arguments> paths() {
            return Stream.of(
                Arguments.of("title", (Function<String, Map<String, Object>>) s ->
                    body(s, "A summary", List.of(paragraph("Text")))),
                Arguments.of("summary", (Function<String, Map<String, Object>>) s ->
                    body("A title", s, List.of(paragraph("Text")))),
                Arguments.of("blocks[0].text", (Function<String, Map<String, Object>>) s ->
                    body(block("heading", "text", s))),
                Arguments.of("blocks[0].text", (Function<String, Map<String, Object>>) s ->
                    body(paragraph(s))),
                Arguments.of("blocks[0].text", (Function<String, Map<String, Object>>) s ->
                    body(block("callout", "variant", "warning", "text", s))),
                Arguments.of("blocks[0].items[1]", (Function<String, Map<String, Object>>) s ->
                    body(block("list", "items", List.of("One", s)))),
                Arguments.of("blocks[0].items[0]", (Function<String, Map<String, Object>>) s ->
                    body(block("steps", "items", List.of(s)))),
                Arguments.of("blocks[0].caption", (Function<String, Map<String, Object>>) s ->
                    body(table(s, List.of("H"), List.of(List.of("c"))))),
                Arguments.of("blocks[0].head[1]", (Function<String, Map<String, Object>>) s ->
                    body(table(null, List.of("H", s), List.of(List.of("a", "b"))))),
                Arguments.of("blocks[0].rows[2][0]", (Function<String, Map<String, Object>>) s ->
                    body(table(null, List.of("H"), List.of(List.of("a"), List.of("b"), List.of(s)))))
            );
        }

        static Stream<Arguments> rules() {
            List<Arguments> rules = List.of(
                Arguments.of("Write to someone@example.com", GuideContentRules.AT_SIGN),
                Arguments.of("Has a \u0000 inside", GuideContentRules.NULL_CHARACTER),
                Arguments.of("See http in the middle", GuideContentRules.LINK),
                Arguments.of("Open HTTPS://example", GuideContentRules.LINK),
                Arguments.of("Ask the team [CONFIRM]", GuideContentRules.CONFIRM),
                Arguments.of("Ask the team [confirm] first", GuideContentRules.CONFIRM),
                Arguments.of("   ", GuideContentRules.BLANK),
                Arguments.of("\r\n\t", GuideContentRules.BLANK),
                Arguments.of("", GuideContentRules.BLANK)
            );
            List<Arguments> all = new ArrayList<>();
            paths().forEach(path -> rules.forEach(rule -> all.add(Arguments.of(
                path.get()[0], path.get()[1], rule.get()[0], rule.get()[1]))));
            return all.stream();
        }

        @ParameterizedTest(name = "{0}: {3}")
        @MethodSource("rules")
        void refused(String path, Function<String, Map<String, Object>> body, String text, String message) {
            assertThat(refusals(body.apply(text))).containsExactly(new FieldError(path, message));
        }

        @ParameterizedTest(name = "{0}: not text")
        @MethodSource("paths")
        void notText(String path, Function<String, Map<String, Object>> body) throws IOException {
            String json = JSON.writeValueAsString(body.apply("PLACEHOLDER")).replace("\"PLACEHOLDER\"", "42");
            Map<String, Object> withNumber = JSON.readValue(json, new TypeReference<>() {
            });

            assertThat(refusals(withNumber)).containsExactly(new FieldError(path, GuideContentRules.NOT_TEXT));
        }

        @Test
        @DisplayName("A string breaking several rules is one refusal")
        void oneRefusalPerString() {
            assertThat(refusals(body("http @ [CONFIRM]", "A summary", List.of(paragraph("Text")))))
                .containsExactly(new FieldError("title", GuideContentRules.AT_SIGN));
        }

        @Test
        @DisplayName("Every offending string is refused, each on its own path")
        void everyOffence() {
            assertThat(refusals(body("a@b", "http", List.of(paragraph("ok"), paragraph("[confirm]")))))
                .containsExactly(new FieldError("title", GuideContentRules.AT_SIGN),
                                 new FieldError("summary", GuideContentRules.LINK),
                                 new FieldError("blocks[1].text", GuideContentRules.CONFIRM));
        }

        @Test
        @DisplayName("A missing title, summary or text is blank")
        void missing() {
            Map<String, Object> body = new HashMap<>();
            body.put("blocks", List.of(block("paragraph")));

            assertThat(refusals(body)).containsExactly(
                new FieldError("title", GuideContentRules.BLANK),
                new FieldError("summary", GuideContentRules.BLANK),
                new FieldError("blocks[0].text", GuideContentRules.BLANK));
        }

        @Test
        @DisplayName("A CRLF or a lone CR counts once, and is stored as a line feed")
        void lineBreaks() {
            int half = GuideContentRules.MAX_TITLE_LENGTH / 2;
            String crlf = "x".repeat(half - 1) + "\r\n" + "x".repeat(half);
            String cr = "x".repeat(half - 1) + "\r" + "x".repeat(half);

            assertThat(parse(body(crlf, "A summary", List.of(paragraph("Text")))).title())
                .isEqualTo("x".repeat(half - 1) + "\n" + "x".repeat(half));
            assertThat(parse(body(cr, "A summary", List.of(paragraph("Text")))).title())
                .isEqualTo("x".repeat(half - 1) + "\n" + "x".repeat(half));
            assertThat(refusals(body(crlf + "x", "A summary", List.of(paragraph("Text")))))
                .extracting(FieldError::field).containsExactly("title");
        }

        @Test
        @DisplayName("Every string is trimmed, and trimming is before the length is measured")
        void trimmed() {
            String padded = "  " + "x".repeat(GuideContentRules.MAX_TITLE_LENGTH) + " \n ";

            GuideContent content = parse(body(padded, " A summary ",
                                              List.of(block("list", "items", List.of("\tOne\t")))));

            assertThat(content.title()).isEqualTo("x".repeat(GuideContentRules.MAX_TITLE_LENGTH));
            assertThat(content.summary()).isEqualTo("A summary");
            assertThat(((GuideBlock.Bullets) content.blocks().get(0)).items()).containsExactly("One");
        }
    }

    @Nested
    @DisplayName("Unknown keys, kinds and variants")
    class Unknown {

        @Test
        void topLevelKey() {
            Map<String, Object> body = body(paragraph("Text"));
            body.put("revision", 3);

            assertThat(refusals(body)).extracting(FieldError::field).containsExactly("revision");
        }

        @ParameterizedTest
        @ValueSource(strings = {"heading", "paragraph", "callout", "list", "steps", "table"})
        void blockKey(String kind) {
            Map<String, Object> block = block(kind, "extra", "value");

            assertThat(refusals(body(block))).contains(
                new FieldError("blocks[0].extra", GuideContentRules.UNKNOWN_KEY));
        }

        @Test
        @DisplayName("Another kind's key is unknown on this kind")
        void anotherKindsKey() {
            assertThat(refusals(body(block("paragraph", "text", "Text", "items", List.of("One")))))
                .containsExactly(new FieldError("blocks[0].items", GuideContentRules.UNKNOWN_KEY));
        }

        @ParameterizedTest
        @ValueSource(strings = {"image", "Paragraph", ""})
        void kind(String kind) {
            assertThat(refusals(body(block(kind, "text", "Text"))))
                .containsExactly(new FieldError("blocks[0].kind", GuideContentRules.UNKNOWN_KIND));
        }

        @Test
        void missingKind() {
            Map<String, Object> block = new HashMap<>();
            block.put("text", "Text");

            assertThat(refusals(body(block)))
                .containsExactly(new FieldError("blocks[0].kind", GuideContentRules.UNKNOWN_KIND));
        }

        @ParameterizedTest
        @ValueSource(strings = {"danger", "Inset", ""})
        void variant(String variant) {
            assertThat(refusals(body(block("callout", "variant", variant, "text", "Text"))))
                .containsExactly(new FieldError("blocks[0].variant", GuideContentRules.UNKNOWN_VARIANT));
        }

        @Test
        void missingVariant() {
            assertThat(refusals(body(block("callout", "text", "Text"))))
                .containsExactly(new FieldError("blocks[0].variant", GuideContentRules.UNKNOWN_VARIANT));
        }

        @Test
        @DisplayName("A block that is not an object is refused on its path")
        void notABlock() {
            assertThat(refusals(body("A title", "A summary", List.of(paragraph("Text"), "text"))))
                .containsExactly(new FieldError("blocks[1]", GuideContentRules.NOT_A_BLOCK));
        }

        @Test
        @DisplayName("Blocks that are not a list are refused")
        void blocksNotAList() {
            assertThat(refusals(body("A title", "A summary", null)))
                .extracting(FieldError::field).containsExactly("blocks");
        }
    }

    @Nested
    @DisplayName("A table's rows")
    class Rows {

        @Test
        @DisplayName("Every row has as many cells as the head")
        void cellCount() {
            Map<String, Object> table = table(null, List.of("A", "B"),
                                              List.of(List.of("a", "b"), List.of("a"), List.of("a", "b", "c")));

            assertThat(refusals(body(table))).containsExactly(
                new FieldError("blocks[0].rows[1]", "Must have 2 cells, one for each column."),
                new FieldError("blocks[0].rows[2]", "Must have 2 cells, one for each column."));
        }

        @Test
        @DisplayName("A row that is not a list is refused on its path")
        void notAList() {
            assertThat(refusals(body(table(null, List.of("A"), List.of(List.of("a"), "a")))))
                .extracting(FieldError::field).containsExactly("blocks[0].rows[1]");
        }
    }

    @Nested
    @DisplayName("Block ids and AAT-only marks")
    class Ids {

        private final UUID markedId = UUID.randomUUID();
        private final UUID plainId = UUID.randomUUID();
        private final List<GuideBlock> current = List.of(
            new GuideBlock.Paragraph(markedId, true, "Only in AAT"),
            new GuideBlock.Paragraph(plainId, false, "Everywhere"));

        private Map<String, Object> kept(UUID id, Map<String, Object> block) {
            Map<String, Object> withId = new LinkedHashMap<>(block);
            withId.put("id", id.toString());
            return withId;
        }

        @Test
        @DisplayName("A kept id keeps its availability wherever it moves, whatever it becomes")
        void keptMoves() {
            GuideContent content = GuideContentRules.parse(body("A title", "A summary", List.of(
                paragraph("New at the top"),
                kept(plainId, paragraph("Everywhere, changed")),
                kept(markedId, block("list", "items", List.of("Now a list"))))), current);

            assertThat(content.blocks()).hasSize(3);
            GuideBlock fresh = content.blocks().get(0);
            assertThat(fresh.id()).isNotIn(markedId, plainId);
            assertThat(fresh.aatOnly()).isFalse();
            assertThat(content.blocks().get(1)).isEqualTo(new GuideBlock.Paragraph(plainId, false,
                                                                                    "Everywhere, changed"));
            assertThat(content.blocks().get(2)).isEqualTo(new GuideBlock.Bullets(markedId, true,
                                                                                  List.of("Now a list")));
        }

        @Test
        @DisplayName("A block left out is removed")
        void removed() {
            GuideContent content = GuideContentRules.parse(body(kept(plainId, paragraph("Everywhere"))), current);

            assertThat(content.blocks()).containsExactly(new GuideBlock.Paragraph(plainId, false, "Everywhere"));
        }

        @ParameterizedTest
        @ValueSource(strings = {"not-a-uuid", "00000000-0000-0000-0000-000000000001"})
        void unknown(String id) {
            Map<String, Object> block = paragraph("Text");
            block.put("id", id);

            assertThat(refusals(body(block), current))
                .containsExactly(new FieldError("blocks[0].id", GuideContentRules.UNKNOWN_ID));
        }

        @Test
        void notAString() {
            Map<String, Object> block = paragraph("Text");
            block.put("id", 7);

            assertThat(refusals(body(block), current))
                .containsExactly(new FieldError("blocks[0].id", GuideContentRules.UNKNOWN_ID));
        }

        @Test
        void repeated() {
            assertThat(refusals(body("A title", "A summary", List.of(
                kept(plainId, paragraph("One")), kept(plainId, paragraph("Two")))), current))
                .containsExactly(new FieldError("blocks[1].id", GuideContentRules.REPEATED_ID));
        }

        @Test
        @DisplayName("Each new block gets its own fresh id")
        void fresh() {
            GuideContent first = parse(body("A title", "A summary", List.of(paragraph("A"), paragraph("B"))));
            GuideContent second = parse(body("A title", "A summary", List.of(paragraph("A"), paragraph("B"))));

            assertThat(Stream.concat(first.blocks().stream(), second.blocks().stream()).map(GuideBlock::id))
                .doesNotHaveDuplicates();
        }

        @ParameterizedTest
        @ValueSource(strings = {"aat-only", "everywhere"})
        @DisplayName("availability is refused in a body, on a kept block and a new one")
        void availability(String value) {
            Map<String, Object> keptBlock = kept(markedId, paragraph("Text"));
            keptBlock.put("availability", value);
            Map<String, Object> newBlock = paragraph("Text");
            newBlock.put("availability", value);

            assertThat(refusals(body("A title", "A summary", List.of(keptBlock, newBlock)), current))
                .containsExactly(new FieldError("blocks[0].availability", GuideContentRules.AVAILABILITY),
                                 new FieldError("blocks[1].availability", GuideContentRules.AVAILABILITY));
        }
    }

    @Test
    @DisplayName("No refusal carries the text it refused")
    void noErrorCarriesTheText() {
        String marker = "Zqxjv";
        List<String> bad = List.of(marker + "@", marker + " http", marker + " [CONFIRM]",
                                   marker.repeat(GuideContentRules.MAX_TEXT_LENGTH));
        for (String text : bad) {
            Map<String, Object> body = body(text, text, List.of(
                paragraph(text), block("callout", "variant", marker, "text", text),
                block(marker, "text", text), block("list", "items", List.of(text)),
                table(text, List.of(text), List.of(List.of(text), List.of(text, text)))));
            Map<String, Object> withId = paragraph("Text");
            withId.put("id", marker);
            withId.put(marker, text);
            List<Map<String, Object>> blocks = new ArrayList<>(castBlocks(body.get("blocks")));
            blocks.add(withId);
            body.put("blocks", blocks);
            body.put(marker, text);

            InvalidInputError error = catchThrowableOfType(InvalidInputError.class, () -> parse(body));

            assertThat(error.getMessage()).doesNotContain(marker);
            assertThat(error.errors()).isNotEmpty()
                .allSatisfy(refusal -> assertThat(refusal.message()).doesNotContain(marker));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> castBlocks(Object blocks) {
        return (List<Map<String, Object>>) blocks;
    }

    @Nested
    @DisplayName("The same content, compared without ids")
    class SameAs {

        private final GuideContent published = new GuideContent("A title", "A summary", List.of(
            new GuideBlock.Paragraph(UUID.randomUUID(), true, "Text"),
            new GuideBlock.Table(UUID.randomUUID(), false, null, List.of("H"), List.of(List.of("c")))));

        @Test
        @DisplayName("Fresh ids are still the same content")
        void freshIds() {
            GuideContent copy = new GuideContent("A title", "A summary", published.blocks().stream()
                .map(block -> block.withId(UUID.randomUUID())).toList());

            assertThat(copy.sameAs(published)).isTrue();
            assertThat(copy).isNotEqualTo(published);
        }

        @Test
        void differences() {
            List<GuideBlock> blocks = published.blocks();
            GuideBlock first = blocks.get(0);
            GuideBlock second = blocks.get(1);

            assertThat(new GuideContent("Another", "A summary", blocks).sameAs(published)).isFalse();
            assertThat(new GuideContent("A title", "Another", blocks).sameAs(published)).isFalse();
            assertThat(new GuideContent("A title", "A summary", List.of(second, first)).sameAs(published)).isFalse();
            assertThat(new GuideContent("A title", "A summary", List.of(first)).sameAs(published)).isFalse();
            assertThat(new GuideContent("A title", "A summary", List.of(
                new GuideBlock.Paragraph(first.id(), false, "Text"), second)).sameAs(published)).isFalse();
            assertThat(new GuideContent("A title", "A summary", List.of(
                first, new GuideBlock.Table(second.id(), false, "Caption", List.of("H"), List.of(List.of("c")))))
                           .sameAs(published)).isFalse();
        }
    }

    @Test
    @DisplayName("A parse of the body a draft would save keeps every block, unchanged")
    void unchangedSave() {
        GuideContent original = parse(body("A title", "A summary", List.of(paragraph("A"), paragraph("B"))));
        List<Map<String, Object>> stored = original.blocks().stream().map(GuideBlock::toStored).toList();

        GuideContent again = GuideContentRules.parse(body("A title", "A summary", stored), original.blocks());

        assertThat(again).isEqualTo(original);
    }

    @Test
    @DisplayName("A stored block of an unknown kind is a bug, not a refusal")
    void storedUnknownKind() {
        Map<String, Object> stored = Map.of("id", UUID.randomUUID().toString(), "kind", "image");

        assertThatThrownBy(() -> GuideContentRules.fromStored("A title", "A summary", List.of(stored)))
            .isInstanceOf(IllegalStateException.class);
    }
}
