package uk.gov.hmcts.reform.deedpoll.config;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uk.gov.hmcts.reform.authorisation.filters.ServiceAuthFilter;
import uk.gov.hmcts.reform.deedpoll.auth.StubIdam;
import uk.gov.hmcts.reform.deedpoll.auth.StubS2s;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link CitizenRateLimitFilter} in the citizen chain, enforced, against the real counter: each citizen spends their
 * own budget, a request the chain refuses spends nothing, and the counter never holds a {@code uid}.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CitizenRateLimitSecurityTest extends AbstractPostgresContainerTest {

    private static final String PATH = "/citizen/applications";
    private static final String WEB = "deed-poll-web-s2s-token";
    private static final String AUDIENCE = "deed-poll-web";
    private static final String BODY = "{\"answers\":{\"forename\":\"Ann\"},\"progress\":[\"name\"]}";

    private static final StubIdam IDAM = new StubIdam();
    private static final StubS2s S2S = new StubS2s();

    static {
        IDAM.start();
        S2S.start();
    }

    @AfterAll
    static void stop() {
        IDAM.stop();
        S2S.stop();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("idam.api.issuer-url", IDAM::issuerUrl);
        registry.add("idam.api.audiences", () -> StubIdam.AUDIENCE);
        registry.add("idam.api.citizen-audiences", () -> AUDIENCE);
        registry.add("idam.s2s-auth.url", S2S::baseUrl);
        registry.add("deedpoll.rate-limit.mode", () -> "enforce");
        registry.add("deedpoll.rate-limit.buckets.citizen-draft-write.limit", () -> "2");
        registry.add("deedpoll.rate-limit.buckets.citizen-draft-write.window", () -> "1h");
        registry.add("deedpoll.rate-limit.buckets.citizen-draft-read.limit", () -> "3");
        registry.add("deedpoll.rate-limit.buckets.citizen-draft-read.window", () -> "1h");
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;

    private String uid;

    @BeforeEach
    void setUp() {
        jdbc.update("DELETE FROM deedpoll_request_budget");
        jdbc.update("DELETE FROM deedpoll_citizen_application");
        S2S.reset();
        S2S.token(WEB, "deed_poll_web");
        IDAM.stubDefaults();
        uid = "limited-" + UUID.randomUUID();
        signIn(uid);
    }

    private void signIn(String as) {
        IDAM.stubUserInfoBody("{\"sub\": \"%s\", \"uid\": \"%s\"}".formatted(StubIdam.SUBJECT, as));
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(ServiceAuthFilter.AUTHORISATION, "Bearer " + WEB);
        headers.setBearerAuth(IDAM.accessToken(c -> c.audience(AUDIENCE).jwtID(UUID.randomUUID().toString())));
        return request.headers(headers).contentType("application/json");
    }

    private int spent() {
        return jdbc.queryForObject("SELECT coalesce(sum(\"count\"), 0) FROM deedpoll_request_budget", Integer.class);
    }

    @Test
    @DisplayName("the write over the limit is 429 with Retry-After, for that citizen only, and reads are apart")
    void refusesOverTheLimit() throws Exception {
        mvc.perform(as(post(PATH)).content(BODY)).andExpect(status().isCreated());
        mvc.perform(as(post(PATH)).content(BODY)).andExpect(status().isCreated());
        mvc.perform(as(post(PATH)).content(BODY)).andExpect(status().isTooManyRequests())
            .andExpect(header().exists(HttpHeaders.RETRY_AFTER));

        mvc.perform(as(get(PATH))).andExpect(status().isOk());

        signIn("limited-other-" + UUID.randomUUID());
        mvc.perform(as(post(PATH)).content(BODY)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("the counter keeps the uid's hash, never the uid")
    void keepsNoUid() throws Exception {
        mvc.perform(as(get(PATH))).andExpect(status().isOk());

        assertThat(jdbc.queryForList("SELECT \"subject\" FROM deedpoll_request_budget", String.class))
            .containsExactly(new CitizenCaller(uid).digest());
    }

    @Test
    @DisplayName("a request the chain refuses spends nothing")
    void refusedSpendsNothing() throws Exception {
        HttpHeaders bearerOnly = new HttpHeaders();
        bearerOnly.setBearerAuth(IDAM.accessToken(c -> c.audience(AUDIENCE).jwtID(UUID.randomUUID().toString())));
        mvc.perform(get(PATH).headers(bearerOnly)).andExpect(status().isUnauthorized());
        mvc.perform(get(PATH).header(ServiceAuthFilter.AUTHORISATION, "Bearer " + WEB))
            .andExpect(status().isUnauthorized());

        assertThat(spent()).isZero();
    }

    @Test
    @DisplayName("a route no bucket names spends nothing")
    void unlistedSpendsNothing() throws Exception {
        mvc.perform(as(get(PATH + "/" + UUID.randomUUID() + "/nothing")));

        assertThat(spent()).isZero();
    }
}
