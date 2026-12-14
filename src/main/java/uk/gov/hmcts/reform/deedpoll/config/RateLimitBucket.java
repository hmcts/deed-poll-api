package uk.gov.hmcts.reform.deedpoll.config;

import org.springframework.http.HttpMethod;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.time.Duration;
import java.util.List;

/**
 * The staff budgets {@link RateLimitFilter} spends from, and the six routes that spend them (abuse-limits plan,
 * decision 1), then the citizen buckets {@link CitizenRateLimitFilter} spends (citizen drafts plan, decision 10,
 * and plan 20261214-citizen-5a, decision 11).
 *
 * <p>Each route is a method and the controller's own path pattern, written as the controller writes it, so
 * {@code RateLimitRoutesTest} can hold every one to a real handler mapping: a route renamed in a controller and
 * not here would otherwise stop being limited, and nothing would say so.
 *
 * <p>{@link #SEARCH}'s one route counts only when it carries {@code q} or {@code where}; that test is the filter's,
 * because it reads the query string. An unfiltered list read is never counted: admin's dashboard makes up to four
 * per view.
 */
public enum RateLimitBucket {

    SEARCH("search", 120, Duration.ofMinutes(1),
           List.of(new Route(HttpMethod.GET, "/caseworker/cases"))),
    EMAIL_PREVIEW("email-preview", 30, Duration.ofMinutes(10),
                  List.of(new Route(HttpMethod.POST, "/caseworker/cases/{id}/emails/{template}/preview"),
                          new Route(HttpMethod.POST, "/caseworker/gazette-notice-previews"))),
    EMAIL_SEND("email-send", 20, Duration.ofHours(1),
               List.of(new Route(HttpMethod.POST, "/caseworker/cases/{id}/emails/{template}"),
                       new Route(HttpMethod.POST, "/caseworker/gazette-notices"),
                       new Route(HttpMethod.POST, "/caseworker/gazette-notices/{batchId}/resends"))),
    UPLOAD("upload", 30, Duration.ofMinutes(10),
           List.of(new Route(HttpMethod.POST, "/caseworker/cases/{id}/documents"))),
    /**
     * A citizen's draft reads; spent by {@link CitizenRateLimitFilter}, never by the staff filter.
     */
    CITIZEN_DRAFT_READ("citizen-draft-read", 300, Duration.ofMinutes(10),
                       List.of(new Route(HttpMethod.GET, "/citizen/applications"),
                               new Route(HttpMethod.GET, "/citizen/applications/{id}"),
                               new Route(HttpMethod.GET, "/citizen/applications/{id}/payment"),
                               new Route(HttpMethod.GET, "/citizen/applications/{id}/documents"))),
    /**
     * A citizen's draft writes, submit and starting a payment: a page save is one PATCH, so a long journey stays well
     * inside it.
     */
    CITIZEN_DRAFT_WRITE("citizen-draft-write", 120, Duration.ofMinutes(10),
                        List.of(new Route(HttpMethod.POST, "/citizen/applications"),
                                new Route(HttpMethod.POST, "/citizen/applications/{id}/submit"),
                                new Route(HttpMethod.POST, "/citizen/applications/{id}/payment"),
                                new Route(HttpMethod.PATCH, "/citizen/applications/{id}"),
                                new Route(HttpMethod.DELETE, "/citizen/applications/{id}"))),
    /**
     * A citizen's uploads to, and removals from, their draft (plan 20261214-citizen-5a, decision 11). An upload also
     * takes the pod's in-flight upload permit ({@link UploadsInFlight}), whatever the mode.
     */
    CITIZEN_DOCUMENT_WRITE("citizen-document-write", 60, Duration.ofMinutes(10),
                           List.of(new Route(HttpMethod.POST, "/citizen/applications/{id}/documents"),
                                   new Route(HttpMethod.DELETE,
                                             "/citizen/applications/{id}/documents/{documentId}")));

    private final String key;
    private final RateLimitProperties.Budget defaultBudget;
    private final List<Route> routes;

    RateLimitBucket(String key, int limit, Duration window, List<Route> routes) {
        this.key = key;
        this.defaultBudget = new RateLimitProperties.Budget(limit, window);
        this.routes = routes;
    }

    /**
     * The name stored in {@code deedpoll_request_budget."bucket"}, logged, and used in the property's key.
     */
    public String key() {
        return key;
    }

    /**
     * Decision 1's numbers, used when {@code deedpoll.rate-limit.buckets} does not name this bucket.
     */
    public RateLimitProperties.Budget defaultBudget() {
        return defaultBudget;
    }

    public List<Route> routes() {
        return routes;
    }

    /**
     * Whether this bucket is a citizen's, spent on {@code /citizen/**} by {@link CitizenRateLimitFilter} and keyed on
     * the citizen's {@code uid}; every other bucket is {@link RateLimitFilter}'s and keyed on a staff {@code sub}.
     */
    public boolean citizen() {
        return routes.stream().allMatch(route -> route.pattern().startsWith("/citizen/"));
    }

    /**
     * One limited operation.
     *
     * @param method  the HTTP method the controller maps
     * @param pattern the path pattern exactly as the controller's mapping composes it
     */
    public record Route(HttpMethod method, String pattern) {

        PathPattern parsed() {
            return PathPatternParser.defaultInstance.parse(pattern);
        }
    }
}
