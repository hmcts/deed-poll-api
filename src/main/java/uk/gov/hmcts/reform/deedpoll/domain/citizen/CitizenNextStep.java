package uk.gov.hmcts.reform.deedpoll.domain.citizen;

/**
 * How long the step a submitted application is waiting at the court for usually takes (plan 20261214-citizen-4a,
 * decision 5), built by {@link CitizenNextSteps} only. Nothing else: never the count behind the median, another
 * percentile or a date.
 *
 * @param usualDays        the step's median in whole calendar days, rounded up, at least 1
 * @param longerThanUsual  whether the calendar days since the step started exceed {@code usualDays}
 */
public record CitizenNextStep(int usualDays, boolean longerThanUsual) {
}
