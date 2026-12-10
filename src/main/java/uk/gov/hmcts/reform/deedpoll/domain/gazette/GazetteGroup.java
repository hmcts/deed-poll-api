package uk.gov.hmcts.reform.deedpoll.domain.gazette;

import java.util.Arrays;
import java.util.Optional;

/**
 * The four spreadsheets of a Gazette batch: the column layout (adult or minor) crossed with whether a judge directed
 * the case without rejecting it. The declaration order is the order the files are made and listed in.
 *
 * <p>The legacy stored kinds {@code adult} and {@code minor} (sheets sent before the split) are not groups.
 */
public enum GazetteGroup {
    ADULT_REFERRED("adult-referred", true, true),
    ADULT_NOT_REFERRED("adult-not-referred", true, false),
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

    /** Whether the group holds cases a judge directed without rejecting. */
    public boolean referred() {
        return referred;
    }

    /** The group of a layout and a referral answer. */
    public static GazetteGroup of(boolean adultLayout, boolean referred) {
        return Arrays.stream(values())
            .filter(group -> group.adultLayout == adultLayout && group.referred == referred)
            .findFirst().orElseThrow();
    }

    /** The group a stored kind names; empty for the legacy kinds and anything unknown. */
    public static Optional<GazetteGroup> fromKey(String key) {
        return Arrays.stream(values()).filter(group -> group.key.equals(key)).findFirst();
    }

    /** The group a file name belongs to; empty for anything but the four new names. */
    public static Optional<GazetteGroup> fromFilename(String filename) {
        return Arrays.stream(values()).filter(group -> group.filename().equals(filename)).findFirst();
    }
}
