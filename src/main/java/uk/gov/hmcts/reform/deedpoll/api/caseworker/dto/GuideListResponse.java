package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideSummary;

import java.util.List;

/**
 * Every guide's published version, as staff read it, ordered by slug. An envelope, so a later field needs no contract
 * change.
 */
public record GuideListResponse(List<GuideSummaryResponse> guides) {

    public static GuideListResponse from(List<GuideSummary> guides) {
        return new GuideListResponse(guides.stream().map(GuideSummaryResponse::from).toList());
    }
}
