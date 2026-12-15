package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import java.util.Arrays;
import java.util.Optional;

/**
 * The spreadsheets a Gazette batch can hold. A new batch uses {@link GazetteLayout#THREE_SHEETS}'s three; the two
 * minor groups split by referral are kept only so batches already sent with four sheets stay readable and resendable,
 * and nothing new is ever put in them. Which layout holds a group, and in which order, is {@link GazetteLayout}'s.
 *
 * <p>The legacy stored kinds {@code adult} and {@code minor} (sheets sent before the four-way split) are not groups.
 */
public enum GazetteGroup {
    ADULT_NOT_REFERRED("adult-not-referred", true, false),
    ADULT_REFERRED("adult-referred", true, true),
    MINORS("minors", false, false),
    MINOR_REFERRED("minor-referred", false, true),
    MINOR_NOT_REFERRED("minor-not-referred", false, false);

    private final String key;
    private final boolean adultLayout;
    private final boolean referred;

    GazetteGroup(String key, boolean adultLayout, boolean referred) {
        this.key = key;
        this.adultLayout = adultLayout;
        this.referred = referred;
    }

    /** The stored kind. */
    public String key() {
        return key;
    }

    /** The attachment's file name. */
    public String filename() {
        return "gazette-" + key + ".xlsx";
    }

    /** The Notify placeholder that carries this group's download link. */
    public String placeholder() {
        return key.replace('-', '_') + "_spreadsheet";
    }

    /** Whether the file uses the adult sheet's 26 columns rather than the minor's 20. */
    public boolean adultLayout() {
        return adultLayout;
    }

    /**
     * Whether the group holds only cases a judge directed without rejecting. False for {@link #MINORS}, which holds
     * every minor whatever the referral answer.
     */
    public boolean referred() {
        return referred;
    }

    /**
     * The group a new batch puts a case in: adults split by the referral answer, every minor in {@link #MINORS}.
     * Never a four-sheet-only group, so nothing new can be made in one.
     */
    public static GazetteGroup forNewBatch(boolean adultLayout, boolean referred) {
        if (!adultLayout) {
            return MINORS;
        }
        return referred ? ADULT_REFERRED : ADULT_NOT_REFERRED;
    }

    /** The group a stored kind names; empty for the legacy kinds and anything unknown. */
    public static Optional<GazetteGroup> fromKey(String key) {
        return Arrays.stream(values()).filter(group -> group.key.equals(key)).findFirst();
    }

    /** The group a file name belongs to; empty for the legacy names and anything unknown. */
    public static Optional<GazetteGroup> fromFilename(String filename) {
        return Arrays.stream(values()).filter(group -> group.filename().equals(filename)).findFirst();
    }
}
