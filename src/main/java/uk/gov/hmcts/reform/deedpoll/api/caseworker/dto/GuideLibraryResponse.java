package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import uk.gov.hmcts.reform.deedpoll.domain.guidance.LibraryGuide;

import java.util.List;

/** Every guide with its published version and its draft, ordered by slug. Admin searches and groups it. */
public record GuideLibraryResponse(List<GuideLibraryEntryResponse> guides) {

    public static GuideLibraryResponse from(List<LibraryGuide> guides) {
        return new GuideLibraryResponse(guides.stream().map(GuideLibraryEntryResponse::from).toList());
    }
}
