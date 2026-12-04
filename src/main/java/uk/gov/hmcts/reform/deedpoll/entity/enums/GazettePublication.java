package uk.gov.hmcts.reform.deedpoll.entity.enums;

/**
 * What goes to the Gazette for a case.
 *
 * <p>Derived, not stored: it is read from {@code publishToLondonGazette} and {@code gazetteCustomised}.
 * The member names are the wire values, so never rename one.
 */
public enum GazettePublication {
    Publish,
    DoNotPublish,
    Customise;

    /**
     * The choice two stored columns make, a case that is not published being DoNotPublish whatever else is set.
     *
     * <p>The order matters: a stale {@code gazetteCustomised} on a case whose boolean was cleared by today's admin
     * must still read as not published, because the ready list and the forms email read the boolean alone.
     */
    public static GazettePublication of(boolean publishToLondonGazette, boolean gazetteCustomised) {
        if (!publishToLondonGazette) {
            return DoNotPublish;
        }
        return gazetteCustomised ? Customise : Publish;
    }

    /**
     * The value {@code publishToLondonGazette} takes for this choice.
     */
    public boolean publishes() {
        return this != DoNotPublish;
    }

    /**
     * The value {@code gazetteCustomised} takes for this choice.
     */
    public boolean customises() {
        return this == Customise;
    }
}
