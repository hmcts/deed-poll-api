package uk.gov.hmcts.reform.deedpoll.auth;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;

/**
 * Reads the citizen a {@code /citizen/**} handler is acting for. Throws on any other kind of caller.
 */
public final class CitizenCallers {

    private CitizenCallers() {
    }

    public static CitizenCaller required() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof CitizenAuthentication citizen) {
            return citizen.caller();
        }
        throw new IllegalStateException("No authenticated citizen on the request: a /citizen/** route is "
            + "admitted only with the citizen's bearer.");
    }
}
