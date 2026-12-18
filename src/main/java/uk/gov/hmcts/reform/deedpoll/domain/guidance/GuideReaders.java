package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;

/**
 * Who may read the published guides on each area's routes (plan 20261218-guidance-editing, decision 3): any member
 * of the area. Which guide a person may read stays admin's rule, because guide text is not case data.
 *
 * <p>The roles repeat {@code StaffArea}'s, as {@code MasterService} does, so the domain does not depend on the
 * security configuration; {@code GuidanceControllerTest} holds the two together.
 */
public enum GuideReaders {

    /**
     * Whoever {@code StaffArea.CASEWORKER} admits.
     */
    @SuppressWarnings("deprecation")
    STAFF(Role.CASEWORKER, Role.TEAM_LEADER, Role.DELIVERY_MANAGER, Role.DEEDPOLL_ADMIN),

    /**
     * Whoever {@code StaffArea.JUDICIAL} admits: the Masters.
     */
    JUDICIAL(Role.JUDICIAL);

    private final Role[] roles;

    GuideReaders(Role... roles) {
        this.roles = roles;
    }

    public Role[] roles() {
        return roles.clone();
    }
}
