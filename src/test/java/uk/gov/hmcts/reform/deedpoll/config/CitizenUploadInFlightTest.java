package uk.gov.hmcts.reform.deedpoll.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import uk.gov.hmcts.reform.deedpoll.auth.CitizenAuthentication;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;
import uk.gov.hmcts.reform.deedpoll.repository.RequestBudgetRepository;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * The citizen upload's share of the pod's in-flight upload permits, and its buckets (plan 20261214-citizen-5a,
 * decision 11).
 */
class CitizenUploadInFlightTest {

    private static final String DOCUMENTS = "/citizen/applications/" + java.util.UUID.randomUUID() + "/documents";

    private final RequestBudgetRepository budget = mock(RequestBudgetRepository.class);

    @org.junit.jupiter.api.BeforeEach
    void withinBudget() {
        org.mockito.Mockito.when(budget.spend(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
            .thenReturn(new RequestBudgetRepository.Spend(1, java.time.Instant.now().plusSeconds(600)));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn() {
        Jwt token = Jwt.withTokenValue("t").header("alg", "none").subject("s").build();
        SecurityContextHolder.getContext().setAuthentication(
            new CitizenAuthentication(token, new CitizenCaller("a-citizen-uid")));
    }

    private static MockHttpServletRequest request(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRequestURI(path);
        return request;
    }

    @Test
    @DisplayName("upload and removal spend citizen-document-write; the list spends citizen-draft-read")
    void buckets() {
        assertThat(CitizenRateLimitFilter.bucketOf(request("POST", DOCUMENTS)))
            .contains(RateLimitBucket.CITIZEN_DOCUMENT_WRITE);
        assertThat(CitizenRateLimitFilter.bucketOf(request("DELETE", DOCUMENTS + "/x")))
            .contains(RateLimitBucket.CITIZEN_DOCUMENT_WRITE);
        assertThat(CitizenRateLimitFilter.bucketOf(request("GET", DOCUMENTS)))
            .contains(RateLimitBucket.CITIZEN_DRAFT_READ);
        assertThat(RateLimitBucket.CITIZEN_DOCUMENT_WRITE.key()).isEqualTo("citizen-document-write");
        assertThat(RateLimitBucket.CITIZEN_DOCUMENT_WRITE.defaultBudget())
            .isEqualTo(new RateLimitProperties.Budget(60, java.time.Duration.ofMinutes(10)));
        assertThat(RateLimitBucket.CITIZEN_DOCUMENT_WRITE.citizen()).isTrue();
        assertThat(RateLimitFilter.bucketOf(request("POST", DOCUMENTS))).as("never the staff filter's").isEmpty();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(RateLimitProperties.Mode.class)
    @DisplayName("a citizen upload while the staff upload holds the only permit is 429 with Retry-After: 5")
    void sharesThePermitWithTheStaffUpload(RateLimitProperties.Mode mode) throws Exception {
        UploadsInFlight shared = new UploadsInFlight(1);
        CitizenRateLimitFilter filter = new CitizenRateLimitFilter(new RateLimitProperties(mode, Map.of(), 1),
            budget, new ObjectMapper(), Clock.systemUTC(), shared);
        signIn();
        assertThat(shared.tryAcquire()).as("the staff upload in flight").isTrue();
        try {
            MockHttpServletResponse response = new MockHttpServletResponse();
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request("POST", DOCUMENTS), response, chain);
            assertThat(chain.getRequest()).isNull();
            assertThat(response.getStatus()).isEqualTo(429);
            assertThat(response.getHeader("Retry-After")).isEqualTo("5");

            MockFilterChain removal = new MockFilterChain();
            filter.doFilter(request("DELETE", DOCUMENTS + "/x"), new MockHttpServletResponse(), removal);
            assertThat(removal.getRequest()).as("a removal buffers nothing and takes no permit").isNotNull();
        } finally {
            shared.release();
        }
    }

    @Test
    @DisplayName("the permit is given back after an upload succeeds and after one throws")
    void releasesThePermit() throws Exception {
        UploadsInFlight shared = new UploadsInFlight(1);
        CitizenRateLimitFilter filter = new CitizenRateLimitFilter(
            new RateLimitProperties(RateLimitProperties.Mode.OFF, Map.of(), 1), budget, new ObjectMapper(),
            Clock.systemUTC(), shared);
        signIn();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request("POST", DOCUMENTS), new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
        assertThatThrownBy(() -> filter.doFilter(request("POST", DOCUMENTS), new MockHttpServletResponse(),
            (request, response) -> {
                throw new IllegalStateException("the controller failed");
            })).isInstanceOf(IllegalStateException.class);
        assertThat(shared.tryAcquire()).isTrue();
        shared.release();
    }

    @Test
    @DisplayName("an unauthenticated upload takes no permit, so the chain's 401 is unchanged")
    void anonymousTakesNoPermit() throws Exception {
        UploadsInFlight shared = new UploadsInFlight(1);
        CitizenRateLimitFilter filter = new CitizenRateLimitFilter(
            new RateLimitProperties(RateLimitProperties.Mode.ENFORCE, Map.of(), 1), budget, new ObjectMapper(),
            Clock.systemUTC(), shared);
        assertThat(shared.tryAcquire()).isTrue();
        try {
            MockFilterChain chain = new MockFilterChain();
            filter.doFilter(request("POST", DOCUMENTS), new MockHttpServletResponse(), chain);
            assertThat(chain.getRequest()).isNotNull();
        } finally {
            shared.release();
        }
        assertThat(Optional.of(shared.permits())).contains(1);
    }
}
