package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;

import java.util.Locale;
import java.util.regex.Pattern;

/** Preserves literal OOXML escape-like text and characters that XML cannot carry directly. */
final class GazetteText {

    private static final Pattern ESCAPE = Pattern.compile("_(?=x[0-9a-fA-F]{4}_)");

    private GazetteText() {
    }

    static String encode(String text) {
        // Excel decodes _x0041_ as A, even in a string cell. Escape its leading underscore first.
        String literal = ESCAPE.matcher(text).replaceAll("_x005F_");
        StringBuilder result = new StringBuilder(literal.length());
        var codePoints = literal.codePoints().iterator();
        while (codePoints.hasNext()) {
            int codePoint = codePoints.nextInt();
            if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) {
                throw invalidUnicode();
            }
            if ((codePoint < 0x20 && codePoint != '\t' && codePoint != '\n' && codePoint != '\r')
                || codePoint == 0xFFFE || codePoint == 0xFFFF) {
                result.append(String.format(Locale.ROOT, "_x%04X_", codePoint));
            } else {
                result.appendCodePoint(codePoint);
            }
        }
        return result.toString();
    }

    private static ConflictError invalidUnicode() {
        return new ConflictError("Correct invalid text characters before Gazette publication.");
    }
}
