package uk.gov.hmcts.reform.deedpoll.domain.auth;

/** Privileged business operations; ordinary casework and judicial roles remain independent. */
public enum Capability {
    OVERRIDE_PRIVACY,
    DELETE_NOTE,
    DELETE_WITNESS,
    MANAGE_SHARED_QUERIES,
    REPAIR_CCD,
    ACCESS_GAZETTE,
    MANAGE_PROCESS_CONFIG,
    /** The referral queue: seeing it, sending referrals to Masters in a window, and reassigning a sent one. */
    ALLOCATE_REFERRALS,
    /** The management information figures: aggregate counts and durations only, never a case. */
    VIEW_MANAGEMENT_INFORMATION,
    /**
     * Permanently deleting an application created in error or duplicated, with a reason; Delivery Managers only
     * (plan 20261118-dm-application-deletion).
     */
    DELETE_APPLICATION,
    /**
     * Editing the staff guidance: the library, a guide's draft, publishing it and restoring an earlier version;
     * Team leaders and Delivery Managers (plan 20261218-guidance-editing). Reading the published guidance needs none.
     */
    EDIT_GUIDANCE
}
