package uk.gov.hmcts.reform.deedpoll.domain.guidance;

import java.time.LocalDateTime;

/**
 * One line of a guide's version history (plan 20261218-guidance-editing, decisions 5 and 9): who published it by name
 * only, never by subject.
 *
 * @param publishedAt null for version 1, the seeded original guidance
 * @param publishedByName null for version 1, the seeded original guidance
 * @param restoredFrom the version a restore copied into the draft this version was published from; null when none was
 */
public record GuideVersionEntry(int version, LocalDateTime publishedAt, String publishedByName,
                                Integer restoredFrom) {
}
