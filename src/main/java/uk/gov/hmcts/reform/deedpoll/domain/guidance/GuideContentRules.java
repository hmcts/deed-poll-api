package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Parses a keyed body into a guide's content, and refuses it field by field (plan 20261218-guidance-editing,
 * decisions 2, 6 and 7).
 *
 * <p>The body is {@code title}, {@code summary} and {@code blocks}, nothing else; a caller whose body also carries a
 * {@code revision} reads and removes it first. Every string is normalised as V69 measures it (a CRLF or a lone CR
 * becomes one line feed) and stripped, then must not be blank, must fit its limit, and must not contain an
 * {@code @}, {@code http} or {@code [CONFIRM]} (the last two in any case), the same rules as admin's
 * {@code FORBIDDEN_TEXT}. Each offending string is one {@link FieldError} on its own path, naming the first rule it
 * breaks. <strong>No error carries the text</strong>: a message names the rule, never the value.
 *
 * <p>Block ids are the server's. A block whose {@code id} is one of the current draft's keeps that id and its
 * stored availability wherever it moves; a block with no id is new, gets a fresh one and has no availability; any
 * other id, and an id given twice, is refused. {@code availability} is never accepted in a body.
 *
 * <p>The limits are public so {@code OpenAPIWriteBodies} can publish them; the version and draft tables' CHECKs
 * repeat the title, summary and block-count limits.
 */
public final class GuideContentRules {

    public static final int MAX_TITLE_LENGTH = 150;
    public static final int MAX_SUMMARY_LENGTH = 300;
    public static final int MAX_TEXT_LENGTH = 2000;
    public static final int MAX_CAPTION_LENGTH = 200;
    /** Each list or steps item, and each table heading or cell. */
    public static final int MAX_ITEM_LENGTH = 500;
    public static final int MIN_BLOCKS = 1;
    public static final int MAX_BLOCKS = 60;
    /** Items in a list or steps block. */
    public static final int MIN_ITEMS = 1;
    public static final int MAX_ITEMS = 30;
    public static final int MIN_COLUMNS = 1;
    public static final int MAX_COLUMNS = 6;
    public static final int MIN_ROWS = 1;
    public static final int MAX_ROWS = 30;

    public static final String TITLE = "title";
    public static final String SUMMARY = "summary";
    public static final String BLOCKS = "blocks";

    /** The body's keys, in their published order. */
    public static final List<String> CONTENT_KEYS = List.of(TITLE, SUMMARY, BLOCKS);

    /** The block kinds, in their published order. */
    public static final List<String> KINDS = List.of("heading", "paragraph", "callout", "list", "steps", "table");

    public static final String REFUSED = "Correct the guide before saving.";

    static final String BLANK = "Enter some text. This must not be blank.";
    static final String NOT_TEXT = "Must be text.";
    static final String AT_SIGN = "Must not contain an @.";
    static final String NULL_CHARACTER = "Must not contain a null character.";
    static final String LINK = "Must not contain a link.";
    static final String CONFIRM = "Must not contain [CONFIRM].";
    static final String UNKNOWN_KEY = "Not a key this may carry.";
    static final String UNKNOWN_KIND = "Must be heading, paragraph, callout, list, steps or table.";
    static final String UNKNOWN_VARIANT = "Must be inset or warning.";
    static final String NOT_A_BLOCK = "Must be a block.";
    static final String AVAILABILITY = "Whether a block shows only in AAT cannot be changed here.";
    static final String UNKNOWN_ID = "Not one of this draft's blocks. Reload the guide before saving.";
    static final String REPEATED_ID = "A block may appear only once.";

    private static final String ID = "id";
    private static final String KIND = "kind";
    private static final String AVAILABILITY_KEY = "availability";
    private static final String TEXT = "text";
    private static final String VARIANT = "variant";
    private static final String ITEMS = "items";
    private static final String CAPTION = "caption";
    private static final String HEAD = "head";
    private static final String ROWS = "rows";

    private static final Map<String, Set<String>> KEYS_BY_KIND = Map.of(
        "heading", Set.of(ID, KIND, TEXT),
        "paragraph", Set.of(ID, KIND, TEXT),
        "callout", Set.of(ID, KIND, VARIANT, TEXT),
        "list", Set.of(ID, KIND, ITEMS),
        "steps", Set.of(ID, KIND, ITEMS),
        "table", Set.of(ID, KIND, CAPTION, HEAD, ROWS)
    );

    private GuideContentRules() {
    }

    /**
     * The content a body describes, its kept blocks resolved against {@code current} (the draft's blocks).
     *
     * @throws InvalidInputError with one {@link FieldError} per refusal, when anything is refused
     */
    public static GuideContent parse(Map<String, ?> body, List<GuideBlock> current) {
        Parse parse = new Parse(current);
        GuideContent content = parse.content(body);
        if (!parse.errors.isEmpty()) {
            throw new InvalidInputError(REFUSED, parse.errors);
        }
        return content;
    }

    /**
     * The text as it is measured and stored: a CRLF or a lone CR is one line feed, and leading and trailing
     * whitespace is stripped.
     */
    public static String normalise(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    /**
     * Content read back from a draft or a version, trusted: the tables hold only what {@link #parse} accepted, or the
     * seed. Blocks are the stored form, {@link GuideBlock#toStored()}.
     */
    public static GuideContent fromStored(String title, String summary, List<? extends Map<String, ?>> blocks) {
        return new GuideContent(title, summary, blocks.stream().map(GuideContentRules::storedBlock).toList());
    }

    private static GuideBlock storedBlock(Map<String, ?> stored) {
        UUID id = UUID.fromString((String) stored.get(ID));
        boolean aatOnly = GuideBlock.AAT_ONLY.equals(stored.get(AVAILABILITY_KEY));
        String kind = (String) stored.get(KIND);
        return switch (kind) {
            case "heading" -> new GuideBlock.Heading(id, aatOnly, (String) stored.get(TEXT));
            case "paragraph" -> new GuideBlock.Paragraph(id, aatOnly, (String) stored.get(TEXT));
            case "callout" -> new GuideBlock.Callout(id, aatOnly, storedVariant(stored.get(VARIANT)),
                                                     (String) stored.get(TEXT));
            case "list" -> new GuideBlock.Bullets(id, aatOnly, storedStrings(stored.get(ITEMS)));
            case "steps" -> new GuideBlock.Steps(id, aatOnly, storedStrings(stored.get(ITEMS)));
            case "table" -> new GuideBlock.Table(id, aatOnly, (String) stored.get(CAPTION),
                                                 storedStrings(stored.get(HEAD)),
                                                 ((List<?>) stored.get(ROWS)).stream()
                                                     .map(GuideContentRules::storedStrings).toList());
            default -> throw new IllegalStateException("A stored guide block has an unknown kind");
        };
    }

    private static GuideBlock.Variant storedVariant(Object value) {
        GuideBlock.Variant variant = GuideBlock.Variant.of(value);
        if (variant == null) {
            throw new IllegalStateException("A stored guide callout has an unknown variant");
        }
        return variant;
    }

    private static List<String> storedStrings(Object value) {
        return ((List<?>) value).stream().map(String.class::cast).toList();
    }

    /** One parse: its refusals, and the ids it has met. A part that is refused parses to null. */
    private static final class Parse {

        private final List<FieldError> errors = new ArrayList<>();
        private final Map<UUID, GuideBlock> current = new HashMap<>();
        private final Set<UUID> seen = new HashSet<>();

        Parse(List<GuideBlock> current) {
            current.forEach(block -> this.current.put(block.id(), block));
        }

        GuideContent content(Map<String, ?> body) {
            for (String key : body.keySet()) {
                if (!CONTENT_KEYS.contains(key)) {
                    refuse(key, "Only title, summary and blocks may be supplied.");
                }
            }
            String title = text(body.get(TITLE), TITLE, MAX_TITLE_LENGTH);
            String summary = text(body.get(SUMMARY), SUMMARY, MAX_SUMMARY_LENGTH);
            List<GuideBlock> blocks = blocks(body.get(BLOCKS));
            return title == null || summary == null || blocks == null ? null
                : new GuideContent(title, summary, blocks);
        }

        private List<GuideBlock> blocks(Object value) {
            List<?> raw = counted(value, BLOCKS, MIN_BLOCKS, MAX_BLOCKS, "blocks");
            if (raw == null) {
                return null;
            }
            List<GuideBlock> blocks = new ArrayList<>();
            boolean complete = true;
            for (int i = 0; i < raw.size(); i++) {
                GuideBlock block = block(raw.get(i), BLOCKS + "[" + i + "]");
                complete &= block != null;
                blocks.add(block);
            }
            return complete ? blocks : null;
        }

        private GuideBlock block(Object value, String path) {
            if (!(value instanceof Map<?, ?> fields)) {
                refuse(path, NOT_A_BLOCK);
                return null;
            }
            Object kind = fields.get(KIND);
            Set<String> keys = kind instanceof String name ? KEYS_BY_KIND.get(name) : null;
            if (keys == null) {
                refuse(path + "." + KIND, UNKNOWN_KIND);
            }
            for (Object key : fields.keySet()) {
                if (AVAILABILITY_KEY.equals(key)) {
                    refuse(path + "." + AVAILABILITY_KEY, AVAILABILITY);
                } else if (keys != null && !keys.contains(key)) {
                    refuse(path + "." + key, UNKNOWN_KEY);
                }
            }
            GuideBlock kept = kept(fields.get(ID), path + "." + ID);
            if (keys == null) {
                return null;
            }
            UUID id = kept == null ? UUID.randomUUID() : kept.id();
            boolean aatOnly = kept != null && kept.aatOnly();
            return switch ((String) kind) {
                case "heading" -> {
                    String text = text(fields.get(TEXT), path + "." + TEXT, MAX_TEXT_LENGTH);
                    yield text == null ? null : new GuideBlock.Heading(id, aatOnly, text);
                }
                case "paragraph" -> {
                    String text = text(fields.get(TEXT), path + "." + TEXT, MAX_TEXT_LENGTH);
                    yield text == null ? null : new GuideBlock.Paragraph(id, aatOnly, text);
                }
                case "callout" -> callout(fields, path, id, aatOnly);
                case "list" -> {
                    List<String> items = strings(fields.get(ITEMS), path + "." + ITEMS, MIN_ITEMS, MAX_ITEMS, "items");
                    yield items == null ? null : new GuideBlock.Bullets(id, aatOnly, items);
                }
                case "steps" -> {
                    List<String> items = strings(fields.get(ITEMS), path + "." + ITEMS, MIN_ITEMS, MAX_ITEMS, "steps");
                    yield items == null ? null : new GuideBlock.Steps(id, aatOnly, items);
                }
                default -> table(fields, path, id, aatOnly);
            };
        }

        /** The current block an id names, or null for a new block; a refused id is null too, and refused. */
        private GuideBlock kept(Object value, String path) {
            if (value == null) {
                return null;
            }
            UUID id = value instanceof String text ? uuid(text) : null;
            GuideBlock kept = id == null ? null : current.get(id);
            if (kept == null) {
                refuse(path, UNKNOWN_ID);
                return null;
            }
            if (!seen.add(id)) {
                refuse(path, REPEATED_ID);
                return null;
            }
            return kept;
        }

        private GuideBlock callout(Map<?, ?> fields, String path, UUID id, boolean aatOnly) {
            GuideBlock.Variant variant = GuideBlock.Variant.of(fields.get(VARIANT));
            if (variant == null) {
                refuse(path + "." + VARIANT, UNKNOWN_VARIANT);
            }
            String text = text(fields.get(TEXT), path + "." + TEXT, MAX_TEXT_LENGTH);
            return variant == null || text == null ? null : new GuideBlock.Callout(id, aatOnly, variant, text);
        }

        private GuideBlock table(Map<?, ?> fields, String path, UUID id, boolean aatOnly) {
            Object rawCaption = fields.get(CAPTION);
            String caption = rawCaption == null ? null : text(rawCaption, path + "." + CAPTION, MAX_CAPTION_LENGTH);
            boolean captionRefused = rawCaption != null && caption == null;
            List<String> head = strings(fields.get(HEAD), path + "." + HEAD, MIN_COLUMNS, MAX_COLUMNS, "columns");
            List<?> rawRows = counted(fields.get(ROWS), path + "." + ROWS, MIN_ROWS, MAX_ROWS, "rows");
            if (rawRows == null) {
                return null;
            }
            List<List<String>> rows = new ArrayList<>();
            boolean complete = true;
            for (int j = 0; j < rawRows.size(); j++) {
                List<String> row = row(rawRows.get(j), path + "." + ROWS + "[" + j + "]", head);
                complete &= row != null;
                rows.add(row);
            }
            return captionRefused || head == null || !complete ? null
                : new GuideBlock.Table(id, aatOnly, caption, head, rows);
        }

        private List<String> row(Object value, String path, List<String> head) {
            List<String> cells = strings(value, path, MIN_COLUMNS, MAX_COLUMNS, "cells");
            if (cells != null && head != null && cells.size() != head.size()) {
                refuse(path, "Must have " + head.size() + (head.size() == 1 ? " cell" : " cells")
                    + ", one for each column.");
                return null;
            }
            return cells;
        }

        /** A list of 1 or more strings, each at most an item's length. */
        private List<String> strings(Object value, String path, int min, int max, String noun) {
            List<?> raw = counted(value, path, min, max, noun);
            if (raw == null) {
                return null;
            }
            List<String> strings = new ArrayList<>();
            boolean complete = true;
            for (int k = 0; k < raw.size(); k++) {
                String text = text(raw.get(k), path + "[" + k + "]", MAX_ITEM_LENGTH);
                complete &= text != null;
                strings.add(text);
            }
            return complete ? strings : null;
        }

        /**
         * The list, when it is one of {@code min} to {@code max} entries; its entries are not read otherwise.
         */
        private List<?> counted(Object value, String path, int min, int max, String noun) {
            if (value instanceof List<?> list && list.size() >= min && list.size() <= max) {
                return list;
            }
            refuse(path, "Must be a list of " + min + " to " + max + " " + noun + ".");
            return null;
        }

        private String text(Object value, String path, int max) {
            if (value != null && !(value instanceof String)) {
                refuse(path, NOT_TEXT);
                return null;
            }
            String text = value == null ? "" : normalise((String) value);
            String problem = problem(text, max);
            if (problem != null) {
                refuse(path, problem);
                return null;
            }
            return text;
        }

        private static String problem(String text, int max) {
            if (text.isEmpty()) {
                return BLANK;
            }
            if (text.codePointCount(0, text.length()) > max) {
                return "Must be at most " + max + " characters.";
            }
            if (text.indexOf('\u0000') >= 0) {
                return NULL_CHARACTER;
            }
            String lower = text.toLowerCase(Locale.ROOT);
            if (text.indexOf('@') >= 0) {
                return AT_SIGN;
            }
            if (lower.contains("http")) {
                return LINK;
            }
            if (lower.contains("[confirm]")) {
                return CONFIRM;
            }
            return null;
        }

        private static UUID uuid(String text) {
            try {
                return UUID.fromString(text);
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }

        private void refuse(String field, String message) {
            errors.add(new FieldError(field, message));
        }
    }
}
