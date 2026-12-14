package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteResendStatus;

import java.util.List;

public record GazetteResendsResponse(List<GazetteResendResponse> resends) {
    public static GazetteResendsResponse from(List<GazetteResendStatus> rows) {
        return new GazetteResendsResponse(rows.stream().map(GazetteResendResponse::from).toList());
    }
}
