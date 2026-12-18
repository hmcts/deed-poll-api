package uk.gov.hmcts.reform.deedpoll.api.caseworker.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** The recipient revision the caller saw; a different current revision sends nothing. */
public record ResendGazetteRequest(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, minimum = "0")
                                   Integer recipientRevision) {
}
