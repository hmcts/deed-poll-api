package uk.gov.hmcts.reform.deedpoll.domain.auth;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** Explicit application grants, independent of role ordering and IDAM role inheritance. */
public final class RoleCapabilities {

    /**
     * The deprecated admin role keeps the Team leader's grants as they stood before management information, and is
     * frozen there: no later capability is granted to it.
     */
    private static final Set<Capability> LEGACY_ADMIN = Set.of(
        Capability.OVERRIDE_PRIVACY, Capability.DELETE_NOTE, Capability.DELETE_WITNESS,
        Capability.MANAGE_SHARED_QUERIES, Capability.REPAIR_CCD, Capability.ALLOCATE_REFERRALS);

    private static final Set<Capability> TEAM_LEADER = teamLeader();

    private static final Map<Role, Set<Capability>> GRANTS = Map.of(
        Role.TEAM_LEADER, TEAM_LEADER,
        Role.DEEDPOLL_ADMIN, LEGACY_ADMIN,
        Role.DELIVERY_MANAGER, deliveryManager());

    private RoleCapabilities() {
    }

    private static Set<Capability> teamLeader() {
        EnumSet<Capability> inherited = EnumSet.copyOf(LEGACY_ADMIN);
        inherited.add(Capability.VIEW_MANAGEMENT_INFORMATION);
        inherited.add(Capability.ACCESS_GAZETTE);
        inherited.add(Capability.EDIT_GUIDANCE);
        return Set.copyOf(inherited);
    }

    private static Set<Capability> deliveryManager() {
        EnumSet<Capability> inherited = EnumSet.copyOf(TEAM_LEADER);
        inherited.add(Capability.MANAGE_PROCESS_CONFIG);
        inherited.add(Capability.DELETE_APPLICATION);
        return Set.copyOf(inherited);
    }

    /** Unmapped roles grant nothing; callers receive an immutable union. */
    public static Set<Capability> forRoles(Collection<Role> roles) {
        EnumSet<Capability> capabilities = EnumSet.noneOf(Capability.class);
        for (Role role : roles) {
            capabilities.addAll(GRANTS.getOrDefault(role, Set.of()));
        }
        return Set.copyOf(capabilities);
    }
}
