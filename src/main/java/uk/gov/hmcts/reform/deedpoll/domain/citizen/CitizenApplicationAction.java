package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/**
 * What a citizen's dashboard offers for one application (plan 20261214, decision 6). These are wire values; never
 * rename a member.
 */
public enum CitizenApplicationAction {
    /**
     * An unsubmitted draft, whatever its payment: payment start is idempotent per draft, so the journey resumes it.
     */
    CONTINUE,
    /** A submitted application: nothing to do from the dashboard. */
    NONE
}
