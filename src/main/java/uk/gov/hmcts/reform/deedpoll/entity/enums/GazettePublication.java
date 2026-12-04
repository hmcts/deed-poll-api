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
    Customise
}
