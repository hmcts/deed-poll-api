package uk.gov.hmcts.reform.deedpoll.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import uk.gov.hmcts.reform.deedpoll.domain.auth.CurrentUser;
import uk.gov.hmcts.reform.deedpoll.domain.auth.Role;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class IdamAuthenticationEqualityTest {

    @Test
    @DisplayName("inherited equality and hashing include the principal, credentials and granted authorities")
    void comparesTheExposedAuthenticationState() {
        CurrentUser caller = CurrentUser.currentUser(List.of(Role.CASEWORKER), "Caseworker", "subject");
        CurrentUser otherCaller = CurrentUser.currentUser(List.of(Role.CASEWORKER), "Another caller", "other-subject");
        Jwt token = Jwt.withTokenValue("credential").header("alg", "RS256").subject("subject").build();
        Jwt otherToken = Jwt.withTokenValue("other-credential").header("alg", "RS256").subject("subject").build();

        IdamAuthentication authentication = new IdamAuthentication(token, caller);
        IdamAuthentication sameAuthentication = new IdamAuthentication(token, caller);

        assertThat(authentication)
            .isEqualTo(sameAuthentication)
            .hasSameHashCodeAs(sameAuthentication)
            .isNotEqualTo(new IdamAuthentication(token, otherCaller))
            .isNotEqualTo(new IdamAuthentication(otherToken, caller))
            .isNotEqualTo(new IdamAuthentication(token, caller, List.of("ccd-access-profile")));
    }
}
