package uk.gov.hmcts.reform.deedpoll.api.caseworker.controller;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.multipart.MultipartHttpServletRequest;
import uk.gov.hmcts.reform.deedpoll.api.AuditedAs;
import uk.gov.hmcts.reform.deedpoll.api.DocumentFileResponses;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.dto.DocumentResponse;
import uk.gov.hmcts.reform.deedpoll.auth.CurrentUsers;
import uk.gov.hmcts.reform.deedpoll.domain.audit.AuditAction;
import uk.gov.hmcts.reform.deedpoll.domain.documents.DocumentSchemas;
import uk.gov.hmcts.reform.deedpoll.domain.documents.DocumentService;
import uk.gov.hmcts.reform.deedpoll.domain.documents.DocumentStore;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadFormInput;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadPolicy;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadedFile;
import uk.gov.hmcts.reform.deedpoll.domain.documents.preview.DocumentPreviewService;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Supporting documents: the upload, the download and the preview.
 *
 * <p>Three of the caseworker operations, and the only three this service exposes on documents. There is deliberately
 * no metadata create, no patch, no delete and no document list -- {@code GET /caseworker/cases/&#123;id&#125;}
 * already carries a case's documents, which is where the detail page reads them, and the remaining domain methods
 * have no consumer. They are implemented and tested in {@code DocumentService}, so exposing one later is a route
 * rather than a design.
 *
 * <p><strong>These are the only caseworker routes that are not JSON in and JSON out</strong>, so they are the only
 * ones that touch transport detail: multipart on the way in, and a stream with its own headers on the way out.
 * Everything that is a decision about the service rather than about HTTP is in {@link UploadPolicy} -- the size
 * limit, the accepted-type list and the wording of both refusals -- so that the SSR form in the sibling web app
 * enforces the same rules from the same constants.
 *
 * <p>No route here is annotated as requiring authentication, and all three do: {@code SecurityConfiguration}
 * authenticates {@code anyRequest()} that is not on a short infrastructure allowlist.
 */
@RestController
@RequestMapping(CaseworkerDocumentController.DOCUMENTS_PATH)
public class CaseworkerDocumentController {

    public static final String DOCUMENTS_PATH = "/caseworker/cases/{id}/documents";

    private final DocumentService documents;
    private final DocumentPreviewService previews;

    public CaseworkerDocumentController(DocumentService documents, DocumentPreviewService previews) {
        this.documents = documents;
        this.previews = previews;
    }

    /**
     * Uploads a file and records the document row that carries it.
     *
     * <p>The bytes go to {@link DocumentStore} and the row records the key it returns, so nothing here knows where
     * a blob actually lives -- which is the seam plan 03 replaces with CDAM.
     *
     * <p>Three things are validated before the domain is called, in the order a caller would want them:
     *
     * <ol>
     *   <li><strong>The form fields</strong>, by {@link DocumentSchemas#parseUploadForm}. The reference records
     *       that the prototype read {@code documentTypeId} and {@code direction} as raw body primitives its
     *       validation pipe skipped, so a typo in the direction reached the database and a missing type id came
     *       back as a foreign-key failure. Both are 400s naming the field.</li>
     *   <li><strong>How many files were sent</strong>, because a request with two is ambiguous and picking one
     *       silently stores something the caller did not choose.</li>
     *   <li><strong>The declared type</strong>, against the upload policy.</li>
     * </ol>
     *
     * <p><strong>An absent file is deliberately not checked here.</strong> {@code uploadDocument} refuses a null
     * with "Select a file to upload", so the message stays with the rule and the SSR form gets the same one. The
     * reference makes the same point and has a test that the domain is reached with no file rather than being
     * pre-empted.
     *
     * <p>The case id comes from the path and never from a form field, so a caller cannot upload into somebody
     * else's case by adding {@code deedPollId} to the body. There is nowhere for such a field to land:
     * {@link UploadFormInput} has no component for it.
     */
    @AuditedAs(AuditAction.DOCUMENT_UPLOADED)
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DocumentResponse upload(@PathVariable("id") String id, MultipartHttpServletRequest request) {
        UploadFormInput form = DocumentSchemas.parseUploadForm(formFields(request));
        UploadedFile file = uploadedFile(request);

        return DocumentResponse.from(documents.uploadDocument(id, form, file, CurrentUsers.required()));
    }

    /**
     * Streams a document's stored file back.
     *
     * <p>Scoped to both ids, so another case's document is not readable through this case's URL; the domain 404s
     * on a document that belongs elsewhere and on a metadata row with no file attached yet, which is a legitimate
     * state rather than an error.
     *
     * <p>The response and its five load-bearing headers are {@link DocumentFileResponses#of}, shared with the
     * judicial download so the two cannot drift.
     *
     * <p>Recorded as {@code DOCUMENT_DOWNLOADED} before the file is opened, and refused if it cannot be: see
     * {@code DocumentService.downloadDocument}'s three-argument form.
     */
    @GetMapping("/{documentId}/file")
    public ResponseEntity<Resource> file(@PathVariable("id") String id,
                                         @PathVariable("documentId") String documentId) {

        return DocumentFileResponses.of(documents.downloadDocument(id, documentId, CurrentUsers.required()));
    }

    /**
     * A read-only PDF rendition of a document, for the admin viewer; {@code /file} keeps serving the original.
     *
     * <p>Scoped exactly as {@link #file} is, and recorded as {@code DOCUMENT_PREVIEWED} -- not as a download -- once,
     * fail-closed, before the original is opened. Rendered on this request and never stored: the response is the
     * whole PDF or one of the four fixed refusals, and {@link DocumentFileResponses#writePreview} deletes the
     * rendition once it is written or the caller has gone.
     */
    @Operation(operationId = "previewCaseDocument",
        summary = "Preview a supporting document as a PDF",
        description = "A read-only rendition of the document as one complete PDF, for viewing in place; the "
            + "original stays on /file, unchanged. PDF passes through after checks, JPEG and PNG become one page, "
            + "a TIFF one page per frame in order (a JPEG-compressed TIFF, Compression 6 or 7, is deliberately not "
            + "previewed and answers PREVIEW_INVALID_DOCUMENT), and DOCX is converted. Scoped to the case as /file "
            + "is: 404 for another case's document, an unknown one, or one with no readable file. Recorded as "
            + "DOCUMENT_PREVIEWED, not DOCUMENT_DOWNLOADED, once per request before the original is opened, and "
            + "refused if that cannot be recorded. No range support: a Range header is ignored and the whole PDF is "
            + "sent. A preview that is not produced is one of four fixed codes, and leaves /file working.")
    @GetMapping("/{documentId}/preview")
    public void preview(@PathVariable("id") String id,
                        @PathVariable("documentId") String documentId,
                        HttpServletResponse response) throws IOException {

        DocumentFileResponses.writePreview(
            previews.caseworkerPreview(id, documentId, CurrentUsers.required(), previews.budget()), response);
    }

    /**
     * The non-file parts of the multipart body, as the schema reads them.
     *
     * <p>Built from the parameter map rather than bound to a {@code Map<String, String>}, so that a parameter
     * sent twice arrives as a list and is refused as "must be text" instead of being silently reduced to its
     * first value. Task 13 records the same trap on {@code ?type=} and the reference records the prototype's
     * version of it: a caller who sent a field twice does not know which value took effect, and a service that
     * picks for them makes that unknowable rather than obvious.
     *
     * <p>Every value is a string, because multipart carries no types. That only shows in {@code direction},
     * whose members are strings anyway.
     */
    private static Map<String, Object> formFields(MultipartHttpServletRequest request) {
        Map<String, Object> fields = new LinkedHashMap<>();
        request.getParameterMap().forEach((name, values) ->
            fields.put(name, values.length == 1 ? values[0] : List.of(values)));
        return fields;
    }

    /**
     * The uploaded file mapped onto the four values the domain takes, or null if none was sent.
     *
     * <p>The mapping is the point of the whole method: {@code uploadDocument} takes an {@link UploadedFile}
     * rather than a {@code MultipartFile}, so the domain has no idea Spring's multipart support exists -- exactly
     * as the reference keeps Multer out of its own. Those four values are all it ever reads.
     *
     * <p>An empty part counts as no file. A form submitted with its file input untouched sends one, and storing a
     * zero-byte blob for it would leave a row that looks downloadable and is not; "Select a file to upload" is
     * the truer answer and is the one the domain gives.
     *
     * @throws uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError if more than one file was sent, or the one
     *     that was is not an accepted type
     */
    private static UploadedFile uploadedFile(MultipartHttpServletRequest request) {
        List<MultipartFile> parts = request.getFiles(UploadPolicy.UPLOAD_FILE_FIELD);
        if (parts.size() > 1) {
            // The transport cannot express "at most one file" the way the reference's parser can, so the count
            // is checked rather than configured -- but the rejection is the policy's, by the reference's own
            // code, so both services say the same thing.
            throw UploadPolicy.uploadLimitRejection("LIMIT_FILE_COUNT");
        }
        MultipartFile part = parts.isEmpty() ? null : parts.get(0);
        if (part == null || part.isEmpty()) {
            return null;
        }

        // Parameters stripped before asking, which the policy's own comment says is the transport's job: a
        // browser may send "application/pdf; charset=binary", and the policy matches exactly so that
        // "application/" can never be read as a prefix.
        String mimeType = withoutParameters(part.getContentType());
        if (!UploadPolicy.isAllowedUploadType(mimeType)) {
            throw UploadPolicy.uploadTypeRejection(mimeType);
        }

        return UploadedFile.of(bytes(part), part.getOriginalFilename(), mimeType);
    }

    private static byte[] bytes(MultipartFile part) {
        try {
            return part.getBytes();
        } catch (IOException failed) {
            // Buffered in memory by the time a handler runs, so this is a genuinely exceptional read failure
            // and not something a caller can correct -- a 500 is the honest answer.
            throw new UncheckedIOException("Could not read the uploaded file", failed);
        }
    }

    /**
     * A {@code Content-Type} reduced to type and subtype, or null if there was none.
     */
    private static String withoutParameters(String contentType) {
        if (contentType == null) {
            return null;
        }
        int parameters = contentType.indexOf(';');
        return (parameters < 0 ? contentType : contentType.substring(0, parameters)).trim();
    }
}
