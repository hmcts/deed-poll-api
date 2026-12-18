package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One block of a guide, exactly the kinds admin's {@code GuideBlock} describes (plan 20261218-guidance-editing,
 * decision 2).
 *
 * <p>Every block has a server-assigned {@link #id()}, carried into every draft and version, and an
 * {@link #aatOnly()} mark that no request may set: a block a body keeps by its id keeps its stored mark wherever it
 * moves, and a new block has none (decision 6). api never filters on the mark; admin does, because only admin knows
 * the environment allowlist.
 */
public sealed interface GuideBlock {

    /**
     * The stored and published value of a marked block's {@code availability}.
     */
    String AAT_ONLY = "aat-only";

    UUID id();

    boolean aatOnly();

    /** The block's kind as it is stored and published. */
    String kind();

    /** The same block under another id, for a copy that must not share ids, and for comparison without them. */
    GuideBlock withId(UUID id);

    /**
     * The stored form: {@code id}, {@code kind}, {@code availability} only when marked, then the kind's own keys.
     */
    default Map<String, Object> toStored() {
        Map<String, Object> stored = new LinkedHashMap<>();
        stored.put("id", id().toString());
        stored.put("kind", kind());
        if (aatOnly()) {
            stored.put("availability", AAT_ONLY);
        }
        putContent(stored);
        return stored;
    }

    /** The kind's own keys, in their published order. */
    void putContent(Map<String, Object> stored);

    /** A callout's two styles. */
    enum Variant {
        INSET("inset"),
        WARNING("warning");

        private final String wire;

        Variant(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        /** The variant a wire value names, or null when it names none. */
        static Variant of(Object value) {
            for (Variant variant : values()) {
                if (variant.wire.equals(value)) {
                    return variant;
                }
            }
            return null;
        }
    }

    record Heading(UUID id, boolean aatOnly, String text) implements GuideBlock {
        public Heading {
            Objects.requireNonNull(id);
            Objects.requireNonNull(text);
        }

        @Override
        public String kind() {
            return "heading";
        }

        @Override
        public GuideBlock withId(UUID newId) {
            return new Heading(newId, aatOnly, text);
        }

        @Override
        public void putContent(Map<String, Object> stored) {
            stored.put("text", text);
        }
    }

    record Paragraph(UUID id, boolean aatOnly, String text) implements GuideBlock {
        public Paragraph {
            Objects.requireNonNull(id);
            Objects.requireNonNull(text);
        }

        @Override
        public String kind() {
            return "paragraph";
        }

        @Override
        public GuideBlock withId(UUID newId) {
            return new Paragraph(newId, aatOnly, text);
        }

        @Override
        public void putContent(Map<String, Object> stored) {
            stored.put("text", text);
        }
    }

    record Callout(UUID id, boolean aatOnly, Variant variant, String text) implements GuideBlock {
        public Callout {
            Objects.requireNonNull(id);
            Objects.requireNonNull(variant);
            Objects.requireNonNull(text);
        }

        @Override
        public String kind() {
            return "callout";
        }

        @Override
        public GuideBlock withId(UUID newId) {
            return new Callout(newId, aatOnly, variant, text);
        }

        @Override
        public void putContent(Map<String, Object> stored) {
            stored.put("variant", variant.wire());
            stored.put("text", text);
        }
    }

    /**
     * A bulleted list; named so it does not shadow {@link java.util.List}.
     */
    record Bullets(UUID id, boolean aatOnly, List<String> items) implements GuideBlock {
        public Bullets {
            Objects.requireNonNull(id);
            items = List.copyOf(items);
        }

        @Override
        public String kind() {
            return "list";
        }

        @Override
        public GuideBlock withId(UUID newId) {
            return new Bullets(newId, aatOnly, items);
        }

        @Override
        public void putContent(Map<String, Object> stored) {
            stored.put("items", items);
        }
    }

    record Steps(UUID id, boolean aatOnly, List<String> items) implements GuideBlock {
        public Steps {
            Objects.requireNonNull(id);
            items = List.copyOf(items);
        }

        @Override
        public String kind() {
            return "steps";
        }

        @Override
        public GuideBlock withId(UUID newId) {
            return new Steps(newId, aatOnly, items);
        }

        @Override
        public void putContent(Map<String, Object> stored) {
            stored.put("items", items);
        }
    }

    /**
     * A table; {@code caption} is null when the table has none, and every row has as many cells as {@code head}.
     */
    record Table(UUID id, boolean aatOnly, String caption, List<String> head, List<List<String>> rows)
        implements GuideBlock {
        public Table {
            Objects.requireNonNull(id);
            head = List.copyOf(head);
            rows = rows.stream().<List<String>>map(List::copyOf).toList();
        }

        @Override
        public String kind() {
            return "table";
        }

        @Override
        public GuideBlock withId(UUID newId) {
            return new Table(newId, aatOnly, caption, head, rows);
        }

        @Override
        public void putContent(Map<String, Object> stored) {
            if (caption != null) {
                stored.put("caption", caption);
            }
            stored.put("head", head);
            stored.put("rows", rows);
        }
    }
}
