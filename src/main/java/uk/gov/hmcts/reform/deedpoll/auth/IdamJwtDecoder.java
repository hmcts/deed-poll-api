package uk.gov.hmcts.reform.deedpoll.auth;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import uk.gov.hmcts.reform.deedpoll.auth.IdamDiscovery.IdamMetadata;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Validates a forwarded IDAM access token: signature, issuer, audience, expiry and kind.
 *
 * <p>Ported from {@code verify()} in {@code apps/api/src/auth/idam.ts}, with Nimbus doing what {@code jose}
 * did there. The part worth not hand-rolling is the key set: the source Nimbus JWKS source caches keys,
 * refetches on an unknown {@code kid}, and rate-limits that refetch so a stream of bogus {@code kid}s
 * cannot be turned into a denial of service against IDAM.
 *
 * <p><strong>Built lazily, not at start-up.</strong> Discovery is a network call, and a service that cannot
 * start because IDAM is briefly unreachable is a service that cannot start during an IDAM deployment. The
 * first request pays for it and {@link IdamDiscovery} remembers it; nothing is remembered on failure, so a
 * blip does not persist.
 *
 * <p><strong>RS256 is pinned rather than left to the token</strong>, because {@code alg} is a field the
 * sender controls -- IDAM signs with RS256 ({@code rse-idam-simulator}'s {@code JwTokenGeneratorService}
 * builds an {@code RS256} header over an {@code RSAKey}). Nimbus would already refuse {@code none} and
 * would fail an HMAC token against an RSA key, so this is braces as well as belt, but the failure it guards
 * against is total and one line is a cheap brace.
 */
public class IdamJwtDecoder implements JwtDecoder {

    private final IdamDiscovery discovery;
    private final IdamProperties properties;
    private final List<String> audiences;

    private final AtomicReference<JwtDecoder> delegate = new AtomicReference<>();

    public IdamJwtDecoder(IdamDiscovery discovery, IdamProperties properties) {
        this(discovery, properties, properties.audiences());
    }

    /**
     * A decoder for a different audience list over the same issuer and keys: the citizen chain's, which accepts
     * {@code deed-poll-web}'s tokens and the staff chains do not.
     */
    public IdamJwtDecoder(IdamDiscovery discovery, IdamProperties properties, List<String> audiences) {
        this.discovery = discovery;
        this.properties = properties;
        this.audiences = audiences == null
            ? List.of()
            : audiences.stream().map(String::trim).filter(audience -> !audience.isEmpty()).toList();
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        return delegate().decode(token);
    }

    /**
     * The decoder, built once from the discovered metadata.
     *
     * <p>Discovery happens <strong>before</strong> this monitor is taken, not inside it. Holding a lock across
     * the network call would recreate at this level the convoy {@link IdamDiscovery#metadata()} guards against:
     * every waiting request would be serialised behind one attempt, each paying a full timeout in turn.
     * {@code metadata()} already limits itself to one concurrent attempt and fails fast, so there is nothing
     * left for this monitor to protect except {@link #build}, which is local construction --
     * {@code withJwkSetUri} does not fetch, the key set is fetched lazily on the first {@code decode}.
     *
     * <p>Two threads racing here may therefore each build a decoder, and one is discarded. That is cheaper than
     * what it buys: an unused decoder has fetched nothing, whereas serialising the build would put IDAM's
     * latency in front of every request.
     */
    private JwtDecoder delegate() {
        JwtDecoder existing = delegate.get();
        if (existing != null) {
            return existing;
        }

        IdamMetadata metadata = discovery.metadata();

        synchronized (this) {
            if (delegate.get() == null) {
                delegate.set(build(metadata));
            }
            return delegate.get();
        }
    }

    private JwtDecoder build(IdamMetadata metadata) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder
            .withJwkSetUri(metadata.jwksUri())
            .jwsAlgorithm(SignatureAlgorithm.RS256)
            // Nimbus would otherwise fetch the key set through a bare RestTemplate, which has no read timeout
            // at all -- and this fetch happens on an unknown `kid`, which is to say during a key rotation and
            // on the request path. See IdamHttp for what an unbounded wait here costs.
            .restOperations(IdamHttp.restTemplate())
            .build();

        // Every claim check in one chain, so the decoder cannot be used without them: the reference's note
        // that doing the checks separately is how one gets forgotten applies just as well here.
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            new JwtTimestampValidator(),
            issuerValidator(trustedIssuers(metadata)),
            new IdamAudienceValidator(audiences),
            new IdamAccessTokenValidator()
        ));

        return decoder;
    }

    /**
     * The discovered issuer first, then the configured additional ones, without repeats.
     *
     * <p>A {@code List} rather than a {@code Set}, because {@code Set.of(...).contains(null)} throws where this
     * must answer false.
     */
    private List<String> trustedIssuers(IdamMetadata metadata) {
        return Stream.concat(Stream.of(metadata.issuer()), properties.additionalIssuers().stream())
            .distinct()
            .toList();
    }

    /**
     * Spring's {@code JwtIssuerValidator} predicate, applied to a list.
     *
     * <p>That validator cannot simply be added once per issuer, because {@link DelegatingOAuth2TokenValidator}
     * requires every member to pass. Nor is Spring's multi-issuer resolver the answer: it discovers a key set per
     * issuer, and these are several names for the one key set discovered from the main issuer -- an additional
     * issuer is never fetched from. The comparison is exact on what Spring hands over, so no prefix, host case,
     * path or trailing slash matches, and the failure reads {@code The iss claim is not valid} as it did. Spring
     * converts the claim through {@code URI.toURL().toExternalForm()} first, which lower-cases the scheme only, as it
     * always has for the main issuer; {@link IdamProperties} converts each configured entry the same way, so the two
     * sides compare alike. {@code toString()} because the claim may arrive as a {@code URL}.
     */
    static JwtClaimValidator<Object> issuerValidator(List<String> trustedIssuers) {
        return new JwtClaimValidator<>(JwtClaimNames.ISS,
                                       iss -> iss != null && trustedIssuers.contains(iss.toString()));
    }
}
