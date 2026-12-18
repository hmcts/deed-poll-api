package uk.gov.hmcts.reform.deedpoll.domain.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import uk.gov.hmcts.reform.deedpoll.domain.ForbiddenError;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoleCapabilitiesTest {

    static Stream<JsonNode> contract() throws IOException {
        try (var input = RoleCapabilitiesTest.class.getResourceAsStream("/auth/staff-permission-contract.json")) {
            List<JsonNode> cases = new ArrayList<>();
            new ObjectMapper().readTree(input).get("cases").forEach(cases::add);
            return cases.stream();
        }
    }

    @ParameterizedTest
    @MethodSource("contract")
    void enforcesContractForArrayAndCommaSeparatedClaims(JsonNode example) {
        List<String> claims = new ArrayList<>();
        example.get("claims").forEach(value -> claims.add(value.asText()));
        List<Capability> expected = new ArrayList<>();
        example.get("capabilities").forEach(value -> expected.add(Capability.valueOf(value.asText())));
        for (Object raw : List.of(claims, String.join(", ", claims))) {
            CurrentUser user = IdamClaims.userFromClaims(Map.of(
                "roles", raw, "name", "Audit name", "sub", "stable-subject",
                "isAdmin", true, "capabilities", List.of("ACCESS_GAZETTE")));
            assertThat(RoleCapabilities.forRoles(user.roles())).containsExactlyInAnyOrderElementsOf(expected);
            for (Capability capability : Capability.values()) {
                assertThat(user.can(capability)).as(example.get("name").asText() + ": " + capability)
                    .isEqualTo(expected.contains(capability));
                if (expected.contains(capability)) {
                    assertThatCode(() -> user.require(capability)).doesNotThrowAnyException();
                } else {
                    assertThatThrownBy(() -> user.require(capability)).isInstanceOf(ForbiddenError.class);
                }
            }
            assertThat(user.roles().contains(Role.JUDICIAL)).isEqualTo(example.get("judicial").asBoolean());
            assertThat(user.isAdmin()).isEqualTo(expected.contains(Capability.OVERRIDE_PRIVACY));
            assertThat(user.name()).isEqualTo("Audit name");
            assertThat(user.noteAuthor().author()).isEqualTo("Audit name");
            assertThat(user.requireUserId()).isEqualTo("stable-subject");
        }
    }

    @Test
    void deliveryManagerInheritsExactlyTeamLeaderPlusProcessConfigAndDeletion() {
        Set<Capability> leader = RoleCapabilities.forRoles(List.of(Role.TEAM_LEADER));
        Set<Capability> manager = RoleCapabilities.forRoles(List.of(Role.DELIVERY_MANAGER));
        assertThat(manager).containsAll(leader);
        assertThat(manager.stream().filter(capability -> !leader.contains(capability)))
            .containsExactlyInAnyOrder(Capability.MANAGE_PROCESS_CONFIG, Capability.DELETE_APPLICATION);
        assertThat(leader).doesNotContain(Capability.MANAGE_PROCESS_CONFIG);
        Set<Capability> legacy = RoleCapabilities.forRoles(List.of(Role.DEEDPOLL_ADMIN));
        assertThat(leader.stream().filter(capability -> !legacy.contains(capability)))
            .containsExactlyInAnyOrder(Capability.VIEW_MANAGEMENT_INFORMATION, Capability.ACCESS_GAZETTE,
                Capability.EDIT_GUIDANCE);
        assertThat(leader).containsAll(legacy);
        assertThat(Role.fromClaimValue("caseworker-deedpoll-admin")).contains(Role.DEEDPOLL_ADMIN);
    }

    @Test
    void teamLeadersDeliveryManagersAndTheLegacyAdminAllocateReferralsAndNobodyElseDoes() {
        for (Role role : Role.values()) {
            assertThat(RoleCapabilities.forRoles(List.of(role)).contains(Capability.ALLOCATE_REFERRALS))
                .as(role.name())
                .isEqualTo(role == Role.TEAM_LEADER || role == Role.DELIVERY_MANAGER || role == Role.DEEDPOLL_ADMIN);
        }
        assertThat(Capability.ALLOCATE_REFERRALS.ordinal()).isEqualTo(Capability.MANAGE_PROCESS_CONFIG.ordinal() + 1);
    }

    @Test
    void teamLeadersAndDeliveryManagersAccessTheGazetteAndNobodyElseDoes() {
        for (Role role : Role.values()) {
            assertThat(RoleCapabilities.forRoles(List.of(role)).contains(Capability.ACCESS_GAZETTE))
                .as(role.name())
                .isEqualTo(role == Role.TEAM_LEADER || role == Role.DELIVERY_MANAGER);
        }
    }

    @Test
    void teamLeadersAndDeliveryManagersViewManagementInformationAndNobodyElseDoes() {
        for (Role role : Role.values()) {
            assertThat(RoleCapabilities.forRoles(List.of(role)).contains(Capability.VIEW_MANAGEMENT_INFORMATION))
                .as(role.name())
                .isEqualTo(role == Role.TEAM_LEADER || role == Role.DELIVERY_MANAGER);
        }
        assertThat(Capability.VIEW_MANAGEMENT_INFORMATION.ordinal())
            .isEqualTo(Capability.ALLOCATE_REFERRALS.ordinal() + 1);
    }

    @Test
    void onlyDeliveryManagersDeleteApplications() {
        for (Role role : Role.values()) {
            assertThat(RoleCapabilities.forRoles(List.of(role)).contains(Capability.DELETE_APPLICATION))
                .as(role.name())
                .isEqualTo(role == Role.DELIVERY_MANAGER);
        }
        // Unions: every role but the Delivery Manager together still cannot delete, and adding it can.
        List<Role> others = Arrays.stream(Role.values()).filter(role -> role != Role.DELIVERY_MANAGER).toList();
        assertThat(RoleCapabilities.forRoles(others)).doesNotContain(Capability.DELETE_APPLICATION);
        List<Role> withManager = new ArrayList<>(others);
        withManager.add(Role.DELIVERY_MANAGER);
        assertThat(RoleCapabilities.forRoles(withManager)).contains(Capability.DELETE_APPLICATION);
        CurrentUser leader = CurrentUser.currentUser(List.of(Role.TEAM_LEADER, Role.JUDICIAL), "Lead", "subject");
        assertThatThrownBy(() -> leader.require(Capability.DELETE_APPLICATION)).isInstanceOf(ForbiddenError.class);
        // Appended, so /me's published order and every earlier capability keep their place.
        assertThat(Capability.DELETE_APPLICATION.ordinal())
            .isEqualTo(Capability.VIEW_MANAGEMENT_INFORMATION.ordinal() + 1);
    }

    @Test
    void teamLeadersAndDeliveryManagersEditTheGuidanceAndNobodyElseDoes() {
        for (Role role : Role.values()) {
            assertThat(RoleCapabilities.forRoles(List.of(role)).contains(Capability.EDIT_GUIDANCE))
                .as(role.name())
                .isEqualTo(role == Role.TEAM_LEADER || role == Role.DELIVERY_MANAGER);
        }
        // The legacy admin's set is frozen, and a Master or a caseworker never edits, even together.
        assertThat(RoleCapabilities.forRoles(List.of(Role.DEEDPOLL_ADMIN, Role.CASEWORKER, Role.JUDICIAL)))
            .doesNotContain(Capability.EDIT_GUIDANCE);
        CurrentUser master = CurrentUser.currentUser(List.of(Role.JUDICIAL, Role.CASEWORKER), "Master", "subject");
        assertThatThrownBy(() -> master.require(Capability.EDIT_GUIDANCE)).isInstanceOf(ForbiddenError.class);
        CurrentUser leader = CurrentUser.currentUser(List.of(Role.TEAM_LEADER), "Lead", "subject");
        assertThatCode(() -> leader.require(Capability.EDIT_GUIDANCE)).doesNotThrowAnyException();
        // Appended after DELETE_APPLICATION, so /me's published order and every earlier capability keep their place.
        assertThat(Capability.values()[Capability.values().length - 1]).isEqualTo(Capability.EDIT_GUIDANCE);
        assertThat(Capability.EDIT_GUIDANCE.ordinal()).isEqualTo(Capability.DELETE_APPLICATION.ordinal() + 1);
    }

    @Test
    void rolesAndCapabilitiesCannotBeMutatedOrIndependentlyAsserted() {
        List<Role> roles = new ArrayList<>(List.of(Role.CASEWORKER));
        CurrentUser user = new CurrentUser(roles, true, "Audit name", "stable-subject", null);
        roles.add(Role.DELIVERY_MANAGER);
        assertThat(user.isAdmin()).isFalse();
        assertThat(user.can(Capability.ACCESS_GAZETTE)).isFalse();
        assertThatThrownBy(() -> user.roles().add(Role.DELIVERY_MANAGER))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> RoleCapabilities.forRoles(List.of(Role.TEAM_LEADER))
            .add(Capability.ACCESS_GAZETTE)).isInstanceOf(UnsupportedOperationException.class);
        CurrentUser manager =
            new CurrentUser(List.of(Role.DELIVERY_MANAGER), false, "Audit name", "stable-subject", null);
        assertThat(manager.isAdmin()).isTrue();
        assertThat(manager.name()).isEqualTo("Audit name");
        assertThat(manager.requireUserId()).isEqualTo("stable-subject");
    }

    @Test
    void missingCapabilityFailsClosedForEveryRole() {
        for (Role role : Role.values()) {
            CurrentUser user = CurrentUser.currentUser(List.of(role), "User", "subject");
            assertThat(user.can(null)).isFalse();
            assertThatThrownBy(() -> user.require(null)).isInstanceOf(ForbiddenError.class);
        }
        assertThat(Arrays.stream(Capability.values()).anyMatch(CurrentUser.ANONYMOUS::can)).isFalse();
    }
}
