package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import uk.gov.hmcts.reform.deedpoll.domain.guidance.GuideVersionEntry;

import java.util.List;

/** A guide's versions, newest first. An envelope, so a later field needs no contract change. */
public record GuideVersionListResponse(List<GuideVersionSummaryResponse> versions) {

    public static GuideVersionListResponse from(List<GuideVersionEntry> versions) {
        return new GuideVersionListResponse(versions.stream().map(GuideVersionSummaryResponse::from).toList());
    }
}
