package uk.gov.hmcts.reform.deedpoll.config;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.http.Fault;
import com.nimbusds.jwt.JWTClaimsSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.hmcts.reform.authorisation.filters.ServiceAuthFilter;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.auth.StubS2s;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;

import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Who reaches {@code /citizen/**}: {@code deed_poll_web}'s S2S token, and nothing else -- not an IDAM bearer on its
 * own, not another service, and not this service.
 *
 * <p>Boots the whole context under {@code config-gen} and {@code test}, as {@link CcdPersistenceSecurityTest} does,
 * because a {@code @WebMvcTest} slice does not get {@link SecurityConfiguration}'s chains. No database, so
 * Docker-free CI runs it. IDAM and S2S are both WireMock.
 *
 * <p>The namespace has no endpoint yet, so {@link CitizenStandIn} stands at {@link #PROBE}. It counts its calls, so a
 * refusal is shown to be the chain's and not the handler's, and it echoes who the security context says the caller
 * is, so an IDAM bearer sent alongside S2S is shown to be ignored rather than used.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles({"config-gen", "test"})
@Import(CitizenSecurityTest.CitizenStandIn.class)
class CitizenSecurityTest {

    private static final String PROBE = "/citizen/stand-in";

    private static final String CITIZEN_AUDIENCE = "deed-poll-web";
    private static final String UID = "citizen-uid-1";

    private static final String WEB = "deed-poll-web-s2s-token";
    private static final String OURSELVES = "deed-poll-api-s2s-token";
    private static final String XUI = "xui-webapp-s2s-token";

    private static final StubIdam IDAM = new StubIdam();
    private static final StubS2s S2S = new StubS2s();

    private static final AtomicInteger REACHED = new AtomicInteger();

    static {
        // Started before the context reads their URLs, as SecurityConfigurationTest explains.
        IDAM.start();
        S2S.start();
    }

    @AfterAll
    static void stopStubs() {
        IDAM.stop();
        S2S.stop();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> CITIZEN_AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
    }

    @Autowired
    private MockMvc mockMvc;

    @BeforeEach
    void stubs() {
        IDAM.stubDefaults();
        IDAM.stubUserInfoBody("""
            {"sub": "%s", "uid": "%s"}
            """.formatted(StubIdam.SUBJECT, UID));
        S2S.reset();
        S2S.token(WEB, "deed_poll_web");
        S2S.token(OURSELVES, "deed_poll_api");
        S2S.token(XUI, "xui_webapp");
        REACHED.set(0);
    }

    @Test
    @DisplayName("refuses a missing ServiceAuthorization with 401, without reaching the handler")
    void refusesNoServiceToken() throws Exception {
        mockMvc.perform(get(PROBE)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(PROBE)).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
    }

    @Test
    @DisplayName("refuses a ServiceAuthorization that S2S cannot verify with 401")
    void refusesAnUnverifiableServiceToken() throws Exception {
        mockMvc.perform(get(PROBE).headers(service("not-a-token"))).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {XUI, OURSELVES})
    @DisplayName("refuses a verified service other than deed_poll_web, this service included, with 403")
    void refusesAnotherService(String token) throws Exception {
        mockMvc.perform(get(PROBE).headers(service(token))).andExpect(status().isForbidden());
        mockMvc.perform(post(PROBE).headers(service(token))).andExpect(status().isForbidden());

        assertThat(REACHED).hasValue(0);
    }

    /**
     * service-auth-provider failing outright, rather than answering about a token, is a refusal too. The S2S library
     * turns an error status or a broken connection into a refused request without calling the rest of the chain, so
     * the chain's {@code permitAll()} is never reached for a token nobody verified.
     */
    @ParameterizedTest
    @ValueSource(ints = {500, 503})
    @DisplayName("refuses deed_poll_web's token with 401 when service-auth-provider answers with an error")
    void refusesWhenServiceAuthProviderErrors(int status) throws Exception {
        S2S.server().stubFor(WireMock.get(urlPathEqualTo("/details")).atPriority(1)
            .willReturn(WireMock.aResponse().withStatus(status)));

        mockMvc.perform(get(PROBE).headers(service(WEB))).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
    }

    @Test
    @DisplayName("refuses deed_poll_web's token with 401 when the connection to service-auth-provider breaks")
    void refusesWhenServiceAuthProviderIsUnreachable() throws Exception {
        S2S.server().stubFor(WireMock.get(urlPathEqualTo("/details")).atPriority(1)
            .willReturn(WireMock.aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));

        mockMvc.perform(get(PROBE).headers(service(WEB))).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
    }

    /**
     * Paths that could mean one thing to the citizen matcher and another to routing never reach a chain: Spring
     * Security's request firewall rejects them with 400 first, whatever token they carry.
     */
    @ParameterizedTest
    @ValueSource(strings = {"/citizen/../caseworker/cases", "/citizen;x/stand-in", "//citizen/stand-in",
        "/citizen/%2e%2e/caseworker/cases", "/citizen%2Fstand-in"})
    @DisplayName("rejects an ambiguous citizen path with 400 before any chain, even with deed_poll_web's token")
    void rejectsAmbiguousPaths(String path) throws Exception {
        // The raw request URI is set directly: building one from a URI would read "//citizen" as a host, and MockMvc
        // would then send a different path from the one under test.
        mockMvc.perform(get(PROBE).headers(service(WEB)).with(request -> {
            request.setRequestURI(path);
            return request;
        })).andExpect(status().isBadRequest());

        assertThat(REACHED).hasValue(0);
    }

    @Test
    @DisplayName("admits deed_poll_web's S2S token with the citizen's bearer, for GET and POST, as the citizen")
    void admitsTheWebApp() throws Exception {
        String expected = new CitizenCaller(UID).logId();

        mockMvc.perform(get(PROBE).headers(citizen(citizenToken())))
            .andExpect(status().isOk())
            .andExpect(content().string(expected));
        mockMvc.perform(post(PROBE).headers(citizen(citizenToken())))
            .andExpect(status().isOk())
            .andExpect(content().string(expected));

        assertThat(REACHED).hasValue(2);
        assertThat(expected).doesNotContain(UID);
    }

    @Test
    @DisplayName("refuses deed_poll_web's S2S token alone with 401: the citizen is the second credential")
    void refusesS2sAlone() throws Exception {
        mockMvc.perform(get(PROBE).headers(service(WEB))).andExpect(status().isUnauthorized());
        mockMvc.perform(post(PROBE).headers(service(WEB))).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
    }

    @Test
    @DisplayName("refuses a bearer for another client, a deed-poll-admin one included, with 401, never asking userinfo")
    void refusesABearerForAnotherClient() throws Exception {
        String staffToken = IDAM.accessToken();
        String adminToken = IDAM.accessToken(claims -> claims.audience("deed-poll-admin"));

        mockMvc.perform(get(PROBE).headers(citizen(staffToken))).andExpect(status().isUnauthorized());
        mockMvc.perform(get(PROBE).headers(citizen(adminToken))).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
        assertThat(userInfoCalls()).isZero();
    }

    @Test
    @DisplayName("refuses an expired bearer, a wrongly signed one and a malformed one with 401")
    void refusesABadBearer() throws Exception {
        String expired = IDAM.accessToken(claims -> claims.audience(CITIZEN_AUDIENCE)
            .expirationTime(Date.from(Instant.now().minusSeconds(600))));
        String forged = IDAM.tokenSignedByAnotherKey(claims -> claims.audience(CITIZEN_AUDIENCE));

        mockMvc.perform(get(PROBE).headers(citizen(expired))).andExpect(status().isUnauthorized());
        mockMvc.perform(get(PROBE).headers(citizen(forged))).andExpect(status().isUnauthorized());
        mockMvc.perform(get(PROBE).headers(citizen("not-a-jwt"))).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
        assertThat(userInfoCalls()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"sub\": \"idam-user-123\"}", "{\"sub\": \"idam-user-123\", \"uid\": \"  \"}",
        "{\"sub\": \"idam-user-123\", \"uid\": 7}"})
    @DisplayName("refuses a bearer whose userinfo has no usable uid with 401")
    void refusesUserInfoWithoutUid(String body) throws Exception {
        IDAM.stubUserInfoBody(body);

        mockMvc.perform(get(PROBE).headers(citizen(citizenToken()))).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
    }

    @Test
    @DisplayName("answers a 5xx, never a 401, when IDAM userinfo is unreachable")
    void idamUnreachableIsServerError() throws Exception {
        IDAM.stubUserInfoStatus(503);

        int status;
        try {
            status = mockMvc.perform(get(PROBE).headers(citizen(citizenToken()))).andReturn().getResponse().getStatus();
        } catch (jakarta.servlet.ServletException | IllegalStateException e) {
            // Unhandled here, as in staff chains: the container answers 500. Never a 401.
            status = 500;
        }

        assertThat(status).isGreaterThanOrEqualTo(500);
        assertThat(REACHED).hasValue(0);
    }

    @Test
    @DisplayName("asks userinfo once for a token used twice, and again for a different token")
    void cachesTheUidPerToken() throws Exception {
        String token = citizenToken();

        mockMvc.perform(get(PROBE).headers(citizen(token))).andExpect(status().isOk());
        mockMvc.perform(get(PROBE).headers(citizen(token))).andExpect(status().isOk());
        assertThat(userInfoCalls()).isEqualTo(1);

        mockMvc.perform(get(PROBE).headers(citizen(citizenToken(claims -> claims.jwtID("another"))))).andExpect(
            status().isOk());
        assertThat(userInfoCalls()).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/caseworker/cases", "/me", "/judicial/referrals/mine"})
    @DisplayName("refuses a deed-poll-web bearer on the staff chains with 401, before any userinfo call")
    void staffChainsRefuseACitizenBearer(String path) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(citizenToken());

        mockMvc.perform(get(path).headers(headers)).andExpect(status().isUnauthorized());

        assertThat(userInfoCalls()).isZero();
    }

    @Test
    @DisplayName("accepts a ServiceAuthorization sent without its Bearer prefix, as the S2S library does")
    void acceptsAnUnprefixedServiceToken() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.set(ServiceAuthFilter.AUTHORISATION, WEB);
        headers.setBearerAuth(citizenToken());

        mockMvc.perform(get(PROBE).headers(headers)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("refuses a caseworker's valid IDAM bearer with no S2S with 401, because a user token is no way in")
    void refusesAnIdamBearerAlone() throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(IDAM.accessToken());

        mockMvc.perform(get(PROBE).headers(headers)).andExpect(status().isUnauthorized());
        mockMvc.perform(post(PROBE).headers(headers)).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
        assertThat(userInfoCalls()).isZero();
    }

    @Test
    @DisplayName("refuses a caseworker's bearer beside deed_poll_web's S2S with 401: it is not the citizen's")
    void refusesACaseworkerBearerBesideTheServiceToken() throws Exception {
        mockMvc.perform(get(PROBE).headers(citizen(IDAM.accessToken()))).andExpect(status().isUnauthorized());

        assertThat(REACHED).hasValue(0);
        assertThat(userInfoCalls()).isZero();
    }

    @Test
    @DisplayName("refuses an unknown citizen path with no S2S with 401, not 404: authorisation comes before routing")
    void refusesAnUnknownPathBeforeRouting() throws Exception {
        mockMvc.perform(get("/citizen/no-such-route")).andExpect(status().isUnauthorized());
        // Admitted, it is the router that answers.
        mockMvc.perform(get("/citizen/no-such-route").headers(citizen(citizenToken())))
            .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("leaves the caseworker namespace refusing deed_poll_web's S2S token without a user")
    void leavesTheCaseworkerNamespaceAlone() throws Exception {
        mockMvc.perform(get("/caseworker/no-such-route").headers(service(WEB))).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/judicial/referrals/mine").headers(service(WEB))).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("leaves /ccd-persistence/** refusing deed_poll_web with 403, under its own allowlist")
    void leavesCcdPersistenceAlone() throws Exception {
        HttpHeaders headers = service(WEB);
        headers.setBearerAuth(IDAM.accessToken());

        mockMvc.perform(get("/ccd-persistence/stand-in").headers(headers)).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("leaves /health public")
    void leavesHealthPublic() throws Exception {
        // config-gen has no database, so the probe itself may report 503. Public means the chain let it answer.
        int status = mockMvc.perform(get("/health")).andReturn().getResponse().getStatus();

        assertThat(status).isIn(200, 503);
    }

    private static String citizenToken() {
        return citizenToken(claims -> {
        });
    }

    private static String citizenToken(Consumer<JWTClaimsSet.Builder> customise) {
        return IDAM.accessToken(claims -> {
            // Unique, because signing is deterministic and the converter caches per token across these tests.
            claims.audience(CITIZEN_AUDIENCE).jwtID(java.util.UUID.randomUUID().toString());
            customise.accept(claims);
        });
    }

    /** deed_poll_web's S2S token beside the given bearer. */
    private static HttpHeaders citizen(String bearer) {
        HttpHeaders headers = service(WEB);
        headers.setBearerAuth(bearer);
        return headers;
    }

    private static HttpHeaders service(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(ServiceAuthFilter.AUTHORISATION, "Bearer " + token);
        return headers;
    }

    private static int userInfoCalls() {
        return IDAM.server().findAll(getRequestedFor(urlPathEqualTo("/o/userinfo"))).size();
    }

    /**
     * Stands where the first citizen endpoint will, counts its calls, and says who the security context holds.
     * Nested in a test class, so component scanning skips it and only this test's {@code @Import} maps it -- which is
     * also why {@code StaffAccessRulesTest} never sees it.
     */
    @RestController
    static class CitizenStandIn {

        static final String ANONYMOUS = "anonymous";

        @GetMapping(PROBE)
        String read() {
            return caller();
        }

        @PostMapping(PROBE)
        String write() {
            return caller();
        }

        private static String caller() {
            REACHED.incrementAndGet();
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            return authentication == null || authentication instanceof AnonymousAuthenticationToken
                ? ANONYMOUS
                : authentication.getName();
        }
    }
}
