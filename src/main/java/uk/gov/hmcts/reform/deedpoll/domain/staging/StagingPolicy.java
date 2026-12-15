package uk.gov.hmcts.reform.deedpoll.domain.staging;

import org.springframework.boot.context.properties.ConfigurationProperties;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadContentPolicy;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadPolicy;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadedFile;

import java.time.Duration;

/**
 * Record and draft ceilings, capacity, expiry and schedule, all explicit. Draft limits are plan 20261214-citizen-5a's
 * decision 4 (Steve): the file counts are fixed here, every byte limit is a setting. Draft stages never expire on a
 * setting: their expiry is their draft's own lifetime cap (decision 5), so there is no draft expiry here.
 *
 * @param draftMaxBytes one draft's live files together
 * @param citizenMaxBytes one citizen's live files across all their drafts; at most {@code draftMaxTotalBytes}
 * @param draftMaxTotalBytes every citizen's live files together, outside {@code maxTotalBytes}, so citizens can never
 *     stop a deed being prepared
 */
@ConfigurationProperties("deedpoll.documents.staging")
public record StagingPolicy(boolean enabled, long maxTotalBytes, int recordMaxFiles,
                            long recordMaxBytes, long draftMaxBytes, long citizenMaxBytes,
                            long draftMaxTotalBytes, Duration recordExpiry, long cleanupIntervalMs,
                            int cleanupRows, long cleanupBytes, Duration cleanupTime) {
    /** One draft file's ceiling: 7 MB, the accepted citizen contract. */
    public static final long DRAFT_FILE_MAX_BYTES = 7340032;
    /** Files on one upload page of one draft. */
    public static final int DRAFT_FIELD_MAX_FILES = 10;
    /** Files on one draft, across both pages. */
    public static final int DRAFT_MAX_FILES = 20;

    public StagingPolicy {
        if (enabled && (maxTotalBytes <= 0 || recordMaxFiles <= 0 || recordMaxBytes <= 0
            || draftMaxBytes <= 0 || citizenMaxBytes <= 0 || draftMaxTotalBytes <= 0
            || citizenMaxBytes > draftMaxTotalBytes || !positive(recordExpiry)
            || cleanupIntervalMs <= 0 || cleanupRows <= 0 || cleanupBytes < UploadPolicy.MAX_UPLOAD_BYTES
            || !positive(cleanupTime))) {
            throw new IllegalArgumentException("Staging requires explicit finite quotas, expiry and cleanup limits");
        }
    }

    public void requireEnabled() {
        if (!enabled) {
            throw new ConflictError("Document staging is disabled");
        }
    }

    public void validate(StageOwner owner, UploadedFile file) {
        requireEnabled();
        long ceiling = owner.kind() == StageOwner.Kind.DRAFT ? DRAFT_FILE_MAX_BYTES : UploadPolicy.MAX_UPLOAD_BYTES;
        if (file.content() == null || file.size() <= 0 || file.size() != file.content().length
            || file.size() > ceiling || !UploadPolicy.isAllowedUploadType(file.mimeType())
            || file.originalName() == null || file.originalName().isBlank() || file.originalName().length() > 255
            || file.originalName().chars().anyMatch(c -> Character.isISOControl(c) || c == '/' || c == '\\')) {
            throw new ConflictError("The staged file has invalid content size or metadata");
        }
        UploadContentPolicy.verify(file);
    }

    public int maxFiles(StageOwner owner) {
        return owner.kind() == StageOwner.Kind.DRAFT ? DRAFT_MAX_FILES : recordMaxFiles;
    }

    public long maxBytes(StageOwner owner) {
        return owner.kind() == StageOwner.Kind.DRAFT ? draftMaxBytes : recordMaxBytes;
    }

    private static boolean positive(Duration value) {
        return value != null && !value.isNegative() && !value.isZero() && value.toMillis() > 0;
    }
}
