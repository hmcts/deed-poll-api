package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * The citizen a {@code /citizen/**} request is made for: their IDAM userinfo {@code uid}, and nothing else.
 *
 * <p>Deliberately not a {@code CurrentUser}, so no staff capability or role check can be satisfied by a citizen. The
 * {@code uid} owns their drafts and is never logged: {@link #logId()} is the short hash that security events and
 * the MDC carry instead.
 *
 * @param uid IDAM's identifier for the citizen, never blank
 */
public record CitizenCaller(String uid) {

    private static final int LOG_ID_BYTES = 6;

    public CitizenCaller {
        if (uid == null || uid.isBlank()) {
            throw new IllegalArgumentException("A citizen has a uid");
        }
    }

    /** A 12-hex-digit prefix of the uid's SHA-256: enough to correlate one citizen's events, not to find them. */
    public String logId() {
        return digest().substring(0, LOG_ID_BYTES * 2);
    }

    /**
     * The uid's whole SHA-256 in hex: what a store that must tell citizens apart keeps instead of the uid, such as
     * the rate-limit counter.
     */
    public String digest() {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(uid.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    @Override
    public String toString() {
        return "CitizenCaller[" + logId() + "]";
    }
}
