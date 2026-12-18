package uk.gov.hmcts.reform.deedpoll.api.judicial.dto;

import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideSummary;

import java.util.List;

/**
 * Every guide's published version, as a Master reads it, ordered by slug. An envelope, so a later field needs no
 * contract change.
 */
public record JudicialGuideList(List<JudicialGuideSummary> guides) {

    public static JudicialGuideList from(List<GuideSummary> guides) {
        return new JudicialGuideList(guides.stream().map(JudicialGuideSummary::from).toList());
    }
}
