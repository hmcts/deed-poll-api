package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/**
 * The status a citizen is shown for one of their applications on deed-poll-web's dashboard.
 *
 * <p>These are the wire values, and they are the citizen's own vocabulary: the caseworker's
 * {@code DeedPollState} never reaches the citizen. {@link CitizenStatuses#of} is the one place a
 * case's state becomes one of these. Never rename a member; web branches on the names.
 */
public enum CitizenApplicationStatus {
    /** An unsubmitted draft. Shown as "In progress". */
    IN_PROGRESS,
    /** The office is waiting for the applicant to confirm something. Shown as "We need you to confirm". */
    CONFIRMATION_NEEDED,
    /** The office asked for further documents. Shown as "We need more information". */
    MORE_INFORMATION_NEEDED,
    /** Received, or ready to be referred to a Master. Shown as "Received". */
    RECEIVED,
    /** Referred to a Master. Shown as "Being considered". */
    BEING_CONSIDERED,
    /** The deed has been sent to be signed. Shown as "Sign and return your deed poll". */
    SIGNATURE_NEEDED,
    /** The signed deed is back and awaits enrolment. Shown as "Being enrolled". */
    BEING_ENROLLED,
    /** Enrolled. Shown as "Enrolled". */
    ENROLLED,
    /** Returned to the applicant. Shown as "Returned". */
    RETURNED
}
