package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDocumentError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDocumentRefusal;

/**
 * The body of a refused citizen document operation: fixed words and the code a client branches on. Never the file's
 * name, size, bytes or a parser diagnostic.
 *
 * @param error the refusal's words, safe to show
 * @param code which refusal it is
 */
public record DocumentError(String error, CitizenDocumentRefusal code) {

    public static DocumentError from(CitizenDocumentError refusal) {
        return new DocumentError(refusal.getMessage(), refusal.refusal());
    }
}
