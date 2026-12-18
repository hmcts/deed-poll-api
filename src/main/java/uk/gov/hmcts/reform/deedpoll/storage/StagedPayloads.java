package uk.gov.hmcts.reform.deedpoll.storage;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadPolicy;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Durable temporary bytes. No expiry for generated deeds; read-back must precede release (Task 4).
 *
 * <p>Two capacities share one table and one lock. Draft stages' payloads (a citizen's uploads) count only against
 * {@code draft-max-total-bytes}; everything else (generated deeds and record stages) only against
 * {@code max-total-bytes}, so citizens filling their capacity can never stop a deed being prepared.
 */
@Component
public class StagedPayloads {
    /** Which capacity a payload counts against. */
    public enum Pool { SHARED, CITIZEN }

    private static final String SHARED_USED = """
        SELECT coalesce(sum(p."sizeBytes"), 0) FROM deedpoll_stagedpayload p
         WHERE NOT EXISTS (SELECT 1 FROM deedpoll_ownedstage s WHERE s.id = p.id AND s."ownerKind" = 'DRAFT')
        """;
    private static final String CITIZEN_USED = """
        SELECT coalesce(sum(p."sizeBytes"), 0) FROM deedpoll_stagedpayload p
          JOIN deedpoll_ownedstage s ON s.id = p.id WHERE s."ownerKind" = 'DRAFT'
        """;

    private final JdbcTemplate jdbc;
    private final long maxBytes;
    private final long draftMaxTotalBytes;

    @Autowired
    public StagedPayloads(JdbcTemplate jdbc,
                          @Value("${deedpoll.documents.staging.max-total-bytes:0}") long maxBytes,
                          @Value("${deedpoll.documents.staging.draft-max-total-bytes:0}") long draftMaxTotalBytes) {
        this.jdbc = jdbc;
        this.maxBytes = maxBytes;
        this.draftMaxTotalBytes = draftMaxTotalBytes;
    }

    /** No citizen capacity: every draft payload is refused. */
    public StagedPayloads(JdbcTemplate jdbc, long maxBytes) {
        this(jdbc, maxBytes, 0);
    }

    /** Fixed advisory-lock identity, independent of configured capacities. Acquire after any case lock. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockQuota() {
        acquireQuotaLock();
    }

    private void acquireQuotaLock() {
        jdbc.execute("SELECT pg_advisory_xact_lock(7340032, 26214400)");
    }

    /** A generated deed's or record stage's payload, against the shared capacity. */
    @Transactional(propagation = Propagation.MANDATORY)
    public String retain(String id, byte[] content) {
        return retainIn(id, content, Pool.SHARED);
    }

    /**
     * Join the reservation transaction, serialising quota admission across every replica/owner. A draft stage's
     * payload is retained before its stage row is written, so it is {@link Pool#CITIZEN} by the caller's word.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public String retain(String id, byte[] content, Pool pool) {
        return retainIn(id, content, pool);
    }

    private String retainIn(String id, byte[] content, Pool pool) {
        long cap = pool == Pool.CITIZEN ? draftMaxTotalBytes : maxBytes;
        if (cap <= 0 || content.length == 0 || content.length > UploadPolicy.MAX_UPLOAD_BYTES) {
            throw new ConflictError("Durable document preparation requires configured capacity and a bounded file");
        }
        acquireQuotaLock();
        long used = usedBytes(pool);
        if (content.length > cap || used > cap - content.length) {
            throw new ConflictError("Document staging capacity has been reached; retained documents were kept");
        }
        String checksum = checksum(content);
        jdbc.update("""
            INSERT INTO deedpoll_stagedpayload (id, content, "sizeBytes", checksum) VALUES (?, ?, ?, ?)
            """, id, content, content.length, checksum);
        return checksum;
    }

    /**
     * The bytes retained against one capacity. Read it under {@link #lockQuota()} to act on it.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long used(Pool pool) {
        return usedBytes(pool);
    }

    private long usedBytes(Pool pool) {
        return jdbc.queryForObject(pool == Pool.CITIZEN ? CITIZEN_USED : SHARED_USED, Long.class);
    }

    public static String checksum(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime", impossible);
        }
    }
}
