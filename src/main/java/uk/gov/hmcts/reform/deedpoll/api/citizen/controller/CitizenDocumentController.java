package uk.gov.hmcts.reform.deedpoll.api.citizen.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import uk.gov.hmcts.reform.deedpoll.api.ApiError;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.CitizenDocumentResponse;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.DocumentError;
import uk.gov.hmcts.reform.deedpoll.auth.CitizenCallers;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDocumentService;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadPolicy;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadedFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.List;

/**
 * A citizen's evidence on their own draft (plan 20261214-citizen-5a, decision 1). Every operation is for the caller's
 * own live, unsubmitted draft; another citizen's, a submitted, an expired and an unknown draft are the same 404. The
 * wire is snake_case, and no checksum, operation id, expiry, subject, stage state or case id is published.
 */
@RestController
@RequestMapping("/citizen/applications/{id}/documents")
public class CitizenDocumentController {

    /** The multipart part naming the upload question. */
    static final String FIELD_PART = "field";

    private final CitizenDocumentService documents;

    public CitizenDocumentController(CitizenDocumentService documents) {
        this.documents = documents;
    }

    @Operation(operationId = "uploadCitizenDocument", summary = "Upload one file to a draft",
        description = "Multipart: one file part (file) and one field part naming the upload question, "
            + "ajuploadsupporting_multiupload_1, consentlettertolodgeonbehalfofanadult_multiupload_1, "
            + "minorsconsentletter_multiupload_1 or courtconsiderationdocuments_multiupload_1. The "
            + "Idempotency-Key header (a UUID, one per file) makes a retry safe: the same key and the same file again "
            + "answers 200 with the same body and stores nothing; the same key with another file is 409 "
            + "OPERATION_REUSED. PDF, JPEG, PNG, TIFF and DOCX only, at most 7 MB, checked before anything is stored. "
            + "At most 10 files per question and 20 per draft, 140 MB per draft and 210 MB across the citizen's "
            + "drafts.")
    @ApiResponses({
        @ApiResponse(responseCode = "201", description = "The file was stored on the draft."),
        @ApiResponse(responseCode = "200", description = "A replay of the same Idempotency-Key and file; nothing "
            + "stored."),
        @ApiResponse(responseCode = "400", description = "DOCUMENT_TYPE, DOCUMENT_TOO_LARGE, DOCUMENT_CONTENT or "
            + "DOCUMENT_EMPTY; or field or Idempotency-Key is missing or invalid.",
            content = @Content(schema = @Schema(implementation = DocumentError.class))),
        @ApiResponse(responseCode = "404", description = "Another citizen's, an expired, a submitted or an unknown "
            + "draft.", content = @Content(schema = @Schema(implementation = ApiError.class))),
        @ApiResponse(responseCode = "409", description = "DOCUMENT_LIMIT_FIELD, DOCUMENT_LIMIT_DRAFT, "
            + "DOCUMENT_LIMIT_CITIZEN, DOCUMENT_CAPACITY or OPERATION_REUSED.",
            content = @Content(schema = @Schema(implementation = DocumentError.class))),
        @ApiResponse(responseCode = "503", description = "DOCUMENT_UPLOAD_UNAVAILABLE: uploads are switched off "
            + "in this environment.", content = @Content(schema = @Schema(implementation = DocumentError.class)))})
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<CitizenDocumentResponse> upload(@PathVariable String id,
                                                          @RequestHeader(name = "Idempotency-Key", required = false)
                                                          String idempotencyKey,
                                                          MultipartHttpServletRequest request) {
        String[] fields = request.getParameterValues(FIELD_PART);
        CitizenDocumentService.Uploaded uploaded = documents.upload(CitizenCallers.required(),
            CitizenApplicationController.parse(id), idempotencyKey, fields == null ? List.of() : Arrays.asList(fields),
            file(request));
        return ResponseEntity.status(uploaded.created() ? HttpStatus.CREATED : HttpStatus.OK)
            .cacheControl(CacheControl.noStore()).body(CitizenDocumentResponse.from(uploaded.file()));
    }

    @Operation(operationId = "listCitizenDocuments", summary = "The files on a draft, in upload order",
        description = "Each live file, in the shape the upload answers, so a resumed draft can show what it holds.")
    @ApiResponses({
        @ApiResponse(responseCode = "200", description = "The draft's files, oldest first."),
        @ApiResponse(responseCode = "404", description = "Another citizen's, an expired, a submitted or an unknown "
            + "draft.", content = @Content(schema = @Schema(implementation = ApiError.class))),
        @ApiResponse(responseCode = "503", description = "DOCUMENT_UPLOAD_UNAVAILABLE.",
            content = @Content(schema = @Schema(implementation = DocumentError.class)))})
    @GetMapping
    public ResponseEntity<List<CitizenDocumentResponse>> list(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(documents.list(
            CitizenCallers.required(), CitizenApplicationController.parse(id)).stream()
            .map(CitizenDocumentResponse::from).toList());
    }

    @Operation(operationId = "removeCitizenDocument", summary = "Remove one file from a draft",
        description = "204, and 204 again for a file already removed.")
    @ApiResponses({
        @ApiResponse(responseCode = "204", description = "The file is no longer on the draft."),
        @ApiResponse(responseCode = "404", description = "Another citizen's, an expired, a submitted or an unknown "
            + "draft, or a file that was never on it.",
            content = @Content(schema = @Schema(implementation = ApiError.class))),
        @ApiResponse(responseCode = "503", description = "DOCUMENT_UPLOAD_UNAVAILABLE.",
            content = @Content(schema = @Schema(implementation = DocumentError.class)))})
    @DeleteMapping("/{documentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable String id, @PathVariable String documentId) {
        documents.remove(CitizenCallers.required(), CitizenApplicationController.parse(id), documentId);
    }

    /**
     * The one file part, or null when none or an empty one was sent (the service answers {@code DOCUMENT_EMPTY}).
     * The declared type is reduced to type and subtype, as the staff upload does.
     */
    private static UploadedFile file(MultipartHttpServletRequest request) {
        List<MultipartFile> parts = request.getFiles(UploadPolicy.UPLOAD_FILE_FIELD);
        if (parts.size() > 1) {
            throw UploadPolicy.uploadLimitRejection("LIMIT_FILE_COUNT");
        }
        MultipartFile part = parts.isEmpty() ? null : parts.getFirst();
        if (part == null || part.isEmpty()) {
            return null;
        }
        String type = part.getContentType();
        if (type != null && type.indexOf(';') >= 0) {
            type = type.substring(0, type.indexOf(';'));
        }
        try {
            return UploadedFile.of(part.getBytes(), part.getOriginalFilename(), type == null ? null : type.trim());
        } catch (IOException failed) {
            throw new UncheckedIOException("Could not read the uploaded file", failed);
        }
    }
}
