package uk.gov.hmcts.reform.deedpoll.auth;

import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;

import java.util.List;

/**
 * An authenticated citizen, as Spring Security holds them: no authorities, because no role is required and none
 * is granted. {@link #getName()} is the hashed log id, never the {@code uid}, so {@link SecurityEvents} and every
 * log line that asks Spring for a name stay free of it.
 */
public class CitizenAuthentication extends AbstractAuthenticationToken {

    private static final long serialVersionUID = 1L;

    private final transient Jwt token;
    private final transient CitizenCaller caller;

    public CitizenAuthentication(Jwt token, CitizenCaller caller) {
        super(List.of());
        this.token = token;
        this.caller = caller;
        setAuthenticated(true);
    }

    public CitizenCaller caller() {
        return caller;
    }

    @Override
    public Object getCredentials() {
        return token;
    }

    @Override
    public Object getPrincipal() {
        return caller;
    }

    @Override
    public String getName() {
        return caller.logId();
    }
}
