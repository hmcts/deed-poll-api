package uk.gov.hmcts.reform.deedpoll.domain.citizen;

import uk.gov.hmcts.reform.deedpoll.domain.deedpoll.DeedPollValidation;
import uk.gov.hmcts.reform.deedpoll.domain.mi.StageTimings;
import uk.gov.hmcts.reform.deedpoll.entity.enums.DeedPollType;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenApplicationRepository.Summary;
import uk.gov.hmcts.reform.deedpoll.repository.CitizenSubmissionRepository.Listed;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Builds a citizen's dashboard lines (plan 20261214, decisions 1, 3 and 6): the one place a draft or a submitted case
 * becomes a {@link CitizenApplicationView}. Only the fields named here are read, so nothing else of a case can reach
 * the citizen.
 */
public final class CitizenApplications {

    /** The kind of an adult's application. */
    public static final String ADULT = "adult";
    /** The kind of a minor's application. */
    public static final String MINOR = "minor";

    /**
     * Newest first by {@code coalesce(updated_at, submitted_at)}, then id as PostgreSQL orders a uuid.
     */
    static final Comparator<CitizenApplicationView> NEWEST_FIRST = Comparator
        .comparing(CitizenApplications::sortedBy, Comparator.reverseOrder())
        .thenComparing(view -> view.id().toString());

    private CitizenApplications() {
    }

    /** A draft's line: in progress, continued from the journey. */
    public static CitizenApplicationView draft(Summary draft) {
        return new CitizenApplicationView(draft.id(), draftKind(draft.journeyType()),
            title(draft.newForename(), draft.newMiddleName(), draft.newSurname()), CitizenApplicationStatus.IN_PROGRESS,
            CitizenApplicationAction.CONTINUE, draft.createdAt(), draft.updatedAt(), draft.expiresAt(), null, null,
            draft.deletable(), draft.paid(), null);
    }

    /**
     * A submitted application's line, from its case, with its next step's usual length from {@code timings}.
     */
    public static CitizenApplicationView submitted(Listed submitted, StageTimings timings) {
        CitizenApplicationStatus status = CitizenStatuses.of(submitted.state(), submitted.awaitingConfirmationSince());
        return new CitizenApplicationView(submitted.draftId(), caseKind(submitted.type()),
            title(submitted.newForename(), submitted.newMiddleName(), submitted.newSurname()), status,
            CitizenApplicationAction.NONE, submitted.startedAt(), null, null, submitted.submittedAt(),
            submitted.reference(), false, false, CitizenNextSteps.of(status, submitted, timings));
    }

    /**
     * Drafts and submitted applications together, newest first. {@code timings} is asked only for a submitted line the
     * rule gives a step and a start date to, so a list of drafts never computes it.
     */
    public static List<CitizenApplicationView> merge(List<Summary> drafts, List<Listed> submitted,
                                                     StageTimings timings) {
        List<CitizenApplicationView> views = new ArrayList<>();
        drafts.forEach(draft -> views.add(draft(draft)));
        submitted.forEach(listed -> views.add(submitted(listed, timings)));
        views.sort(NEWEST_FIRST);
        return List.copyOf(views);
    }

    /**
     * The journey's {@code journeytype_radios_1}: Adult or Minor, anything else unknown.
     */
    static String draftKind(String journeyType) {
        if ("Adult".equals(journeyType)) {
            return ADULT;
        }
        if ("Minor".equals(journeyType)) {
            return MINOR;
        }
        return null;
    }

    /** A case's kind: minor for the minor types, adult for every other known type, null for none or Unknown. */
    static String caseKind(DeedPollType type) {
        if (type == null || type == DeedPollType.Unknown) {
            return null;
        }
        return DeedPollValidation.isMinor(type) ? MINOR : ADULT;
    }

    /** The name parts that are present, trimmed and joined with single spaces; null when none is. */
    static String title(String forename, String middleName, String surname) {
        String joined = Stream.of(forename, middleName, surname).filter(Objects::nonNull).map(String::strip)
            .filter(part -> !part.isEmpty()).collect(Collectors.joining(" "));
        return joined.isEmpty() ? null : joined;
    }

    /** For the comparator's sake: the instant a line sorts by. */
    static Instant sortedBy(CitizenApplicationView view) {
        return view.updatedAt() != null ? view.updatedAt() : view.submittedAt();
    }
}
