package uk.gov.hmcts.reform.deedpoll.auth;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import uk.gov.hmcts.reform.deedpoll.domain.UnauthorizedError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenCaller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Turns a validated citizen token into the {@link CitizenCaller} it names, by IDAM's userinfo {@code uid}.
 *
 * <p><strong>The one cached userinfo read.</strong> A citizen's journey is many requests on one token, and what is
 * read is an identifier, not authorisation data, so the {@code uid} is kept per token: keyed on the token's
 * SHA-256 (the token itself is never held), for at most {@link #MAX_AGE} or the token's remaining life, whichever
 * is shorter. Staff userinfo stays uncached ({@link IdamUserInfoClient}). A userinfo response without a non-blank
 * {@code uid} is a 401; IDAM unreachable propagates as a 5xx, never a 401.
 */
public class CitizenAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    static final Duration MAX_AGE = Duration.ofMinutes(5);
    private static final int MAX_ENTRIES = 10_000;

    private final IdamUserInfoClient userInfoClient;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public CitizenAuthenticationConverter(IdamUserInfoClient userInfoClient, Clock clock) {
        this.userInfoClient = userInfoClient;
        this.clock = clock;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt token) {
        String key = sha256(token.getTokenValue());
        Instant now = clock.instant();

        Cached cached = cache.get(key);
        if (cached != null && cached.until().isAfter(now)) {
            return new CitizenAuthentication(token, new CitizenCaller(cached.uid()));
        }

        String uid = fetchUid(token);

        Instant until = now.plus(MAX_AGE);
        if (token.getExpiresAt() != null && token.getExpiresAt().isBefore(until)) {
            until = token.getExpiresAt();
        }
        if (until.isAfter(now)) {
            remember(key, new Cached(uid, until), now);
        }
        return new CitizenAuthentication(token, new CitizenCaller(uid));
    }

    private String fetchUid(Jwt token) {
        Map<String, Object> claims;
        try {
            claims = userInfoClient.claims(token.getTokenValue(), token.getSubject());
        } catch (UnauthorizedError e) {
            throw new InvalidBearerTokenException(e.getMessage(), e);
        }
        Object uid = claims.get("uid");
        if (!(uid instanceof String text) || text.isBlank()) {
            throw new InvalidBearerTokenException("IDAM userinfo names no uid");
        }
        return text;
    }

    private void remember(String key, Cached entry, Instant now) {
        if (cache.size() >= MAX_ENTRIES) {
            cache.values().removeIf(existing -> !existing.until().isAfter(now));
            if (cache.size() >= MAX_ENTRIES) {
                return;
            }
        }
        cache.put(key, entry);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    private record Cached(String uid, Instant until) {
    }
}
