package uk.gov.hmcts.reform.deedpoll.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.http.server.RequestPath;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import uk.gov.hmcts.reform.deedpoll.api.ApiError;
import uk.gov.hmcts.reform.deedpoll.auth.CitizenAuthentication;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;
import uk.gov.hmcts.reform.deedpoll.repository.RequestBudgetRepository;
import uk.gov.hmcts.reform.deedpoll.repository.RequestBudgetRepository.Spend;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * {@link RateLimitFilter}'s shape for {@code /citizen/**} (citizen drafts plan, decision 10): per-citizen budgets,
 * spent after the chain's authorisation by a verified citizen only.
 *
 * <p>Keyed on the SHA-256 of the {@code uid} ({@link CitizenCaller#digest()}), so the shared counter table never
 * holds a {@code uid} and a log line carries only {@link CitizenCaller#logId()}. It reads nothing from the request
 * body, parameters or query string: the bucket is decided by method and path alone. It honours
 * {@code RATE_LIMIT_MODE} exactly as the staff filter does ({@code off} counts nothing, {@code observe} counts and
 * logs, {@code enforce} refuses with 429), and a counter that cannot answer admits the request. Only the citizen
 * buckets are matched, and the staff filter matches none of them. There is no upload bucket: no citizen upload exists
 * (Task 4 of the plan was skipped).
 *
 * <p>Not a bean, for {@link RateLimitFilter}'s reason: Boot would register it on every path.
 */
public class CitizenRateLimitFilter extends OncePerRequestFilter {

    private static final Logger LOG = LoggerFactory.getLogger(CitizenRateLimitFilter.class);

    private static final List<Matcher> MATCHERS = Arrays.stream(RateLimitBucket.values())
        .filter(RateLimitBucket::citizen)
        .flatMap(bucket -> bucket.routes().stream().map(route -> new Matcher(bucket, route, route.parsed())))
        .toList();

    private final RateLimitProperties properties;
    private final RequestBudgetRepository budget;
    private final ObjectMapper json;
    private final Clock clock;

    public CitizenRateLimitFilter(RateLimitProperties properties, RequestBudgetRepository budget, ObjectMapper json,
                                  Clock clock) {
        this.properties = properties;
        this.budget = budget;
        this.json = json;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {

        Optional<RateLimitBucket> bucket = bucketOf(request);
        Optional<CitizenCaller> caller = bucket.isPresent() ? callerOf() : Optional.empty();
        if (bucket.isPresent() && caller.isPresent() && properties.mode() != RateLimitProperties.Mode.OFF) {
            Optional<Duration> refusal = spend(caller.get(), bucket.get());
            if (refusal.isPresent() && properties.mode() == RateLimitProperties.Mode.ENFORCE) {
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setHeader(HttpHeaders.RETRY_AFTER,
                    Long.toString(RateLimitFilter.retryAfterSeconds(refusal.get())));
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                json.writeValue(response.getOutputStream(), ApiError.of(RateLimitFilter.REFUSAL));
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private Optional<Duration> spend(CitizenCaller caller, RateLimitBucket bucket) {
        RateLimitProperties.Budget allowance = properties.budget(bucket);
        Instant now = clock.instant();
        Spend spent;
        try {
            spent = budget.spend(caller.digest(), bucket.key(), now, allowance.window());
        } catch (RuntimeException unavailable) {
            LOG.warn("rate_limit unavailable bucket={} reason={}", bucket.key(),
                     unavailable.getClass().getSimpleName());
            return Optional.empty();
        }
        if (spent.count() <= allowance.limit()) {
            return Optional.empty();
        }
        LOG.warn("rate_limit bucket={} mode={} subject={} count={} limit={}",
                 bucket.key(), properties.mode().key(), caller.logId(), spent.count(), allowance.limit());
        return Optional.of(Duration.between(now, spent.windowEnd()));
    }

    private static Optional<CitizenCaller> callerOf() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication instanceof CitizenAuthentication citizen && citizen.isAuthenticated()
            ? Optional.of(citizen.caller())
            : Optional.empty();
    }

    static Optional<RateLimitBucket> bucketOf(HttpServletRequest request) {
        PathContainer path = RequestPath.parse(request.getRequestURI(), request.getContextPath())
            .pathWithinApplication();
        // Spring MVC answers HEAD from the GET handler, so a HEAD read costs what a GET does.
        String method = "HEAD".equalsIgnoreCase(request.getMethod()) ? "GET" : request.getMethod();
        for (Matcher matcher : MATCHERS) {
            if (matcher.route.method().matches(method) && matcher.pattern.matches(path)) {
                return Optional.of(matcher.bucket);
            }
        }
        return Optional.empty();
    }

    private record Matcher(RateLimitBucket bucket, RateLimitBucket.Route route, PathPattern pattern) {
    }
}
