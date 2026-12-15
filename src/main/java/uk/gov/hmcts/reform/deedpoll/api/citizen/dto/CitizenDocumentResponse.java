package uk.gov.hmcts.reform.deedpoll.api.citizen.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import uk.gov.hmcts.reform.deedpoll.domain.staging.OwnedStaging.DraftFile;

/**
 * One file on a citizen's draft, as its owner reads it (plan 20261214-citizen-5a, decision 1). Never its checksum,
 * operation id, expiry, subject, stage state or any case id.
 *
 * @param id the file's id, which removal names
 * @param field the upload question it answers
 * @param name the file's name as stored
 * @param mimeType its declared type
 * @param sizeBytes its size in bytes
 */
public record CitizenDocumentResponse(String id, String field, String name,
                                      @JsonProperty("mime_type") String mimeType,
                                      @JsonProperty("size_bytes") int sizeBytes) {

    public static CitizenDocumentResponse from(DraftFile file) {
        return new CitizenDocumentResponse(file.id(), file.field().wireName(), file.originalName(), file.mimeType(),
            file.size());
    }
}
