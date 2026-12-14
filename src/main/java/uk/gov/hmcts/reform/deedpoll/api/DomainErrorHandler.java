package uk.gov.hmcts.reform.deedpoll.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.DocumentError;
import uk.gov.hmcts.reform.deedpoll.api.citizen.dto.DraftError;
import uk.gov.hmcts.reform.deedpoll.auth.SecurityEvents;
import uk.gov.hmcts.reform.deedpoll.domain.ConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.FieldError;
import uk.gov.hmcts.reform.deedpoll.domain.ForbiddenError;
import uk.gov.hmcts.reform.deedpoll.domain.IncompleteDataError;
import uk.gov.hmcts.reform.deedpoll.domain.InvalidInputError;
import uk.gov.hmcts.reform.deedpoll.domain.NotFoundError;
import uk.gov.hmcts.reform.deedpoll.domain.UnauthorizedError;
import uk.gov.hmcts.reform.deedpoll.domain.UpstreamFailureError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDocumentError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDocumentRefusal;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenDraftConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenEvidenceRetryError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenPaymentUnavailableError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenSubmitUnavailableError;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.PaymentGateUnavailableException;
import uk.gov.hmcts.reform.deedpoll.domain.citizen.PaymentRefusedException;
import uk.gov.hmcts.reform.deedpoll.domain.deletion.DeletionConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.deletion.DeletionFence;
import uk.gov.hmcts.reform.deedpoll.domain.documents.UploadPolicy;
import uk.gov.hmcts.reform.deedpoll.domain.documents.deletion.DocumentDeletionConflictError;
import uk.gov.hmcts.reform.deedpoll.domain.documents.preview.PreviewError;
import uk.gov.hmcts.reform.deedpoll.domain.gazette.GazetteRefusal;

import java.time.Duration;
import java.util.List;

/**
 * Turns the domain's errors into status codes, once for the whole service.
 *
 * <p>Ported from {@code apps/api/src/errors.ts}, and the mapping is that file's: 400 for
 * {@link InvalidInputError}, 404 for {@link NotFoundError}, 401 for {@link UnauthorizedError}, 403 for
 * {@link ForbiddenError}, 409 for {@link ConflictError}. Two are not the reference's, because the reference sent
 * no email and so had nothing to answer them for: 422 for {@link IncompleteDataError} and 502 for
 * {@link UpstreamFailureError}, each argued on the error itself. Doing it in one place rather than per handler is
 * why every controller can call the domain and throw, and why a missing case cannot answer 404 on one route and
 * 500 on another.
 *
 * <p>This is also what keeps the domain free of HTTP. {@code NotFoundError} is not a
 * {@code ResponseStatusException} and none of the ported services knows what a status code is -- the same
 * services will later be called by a CCD callback and by the citizen namespace, where the right answer to a
 * missing record is not necessarily a 404.
 *
 * <p><strong>There is deliberately no catch-all {@code Exception} handler</strong>, which the reference has and
 * needs. Express leaks a stack trace from an unhandled rejection, so {@code errors.ts} intercepts everything
 * and substitutes a generic message. Spring Boot already answers 500 with a body carrying no message and no
 * trace, and a handler broad enough to catch an unrecognised failure here would also catch Spring MVC's own
 * signalling -- {@code NoResourceFoundException} for an unknown path, for one -- and turn a correct 404 into a
 * 500. The narrow mapping is the safer one; the generic answer is the framework's default rather than
 * something restated.
 */
@RestControllerAdvice
public class DomainErrorHandler {

    /**
     * A rejected payload, with the failures attributed to their fields.
     *
     * <p>The field list is not decoration: the reference records that a message-only error quietly downgrades
     * every field-level failure to an unattributed banner, and the forms render each one against its own input.
     */
    @ExceptionHandler(InvalidInputError.class)
    public ResponseEntity<ApiError> invalidInput(InvalidInputError error) {
        return ResponseEntity.badRequest().body(ApiError.of(error.getMessage(), error.errors()));
    }

    /**
     * No such record, or none visible in the scope it was asked for.
     *
     * <p>This, the 401 and 403 below and the 502 for a failed store read preset their JSON type rather than
     * negotiating it, because they are what a binary route refuses with before it has produced anything: a document
     * preview client asks for {@code application/pdf}, no converter writes an {@link ApiError} as that, and a
     * negotiated refusal would be lost and answered 500 instead.
     */
    @ExceptionHandler(NotFoundError.class)
    public ResponseEntity<ApiError> notFound(NotFoundError error) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
            .body(ApiError.of(error.getMessage()));
    }

    /**
     * The caller has not proved who they are.
     *
     * <p>{@code WWW-Authenticate} is what makes this a 401 rather than just a number: RFC 9110 section 11.6.1
     * requires it, and it is how a client knows which scheme to retry with. Spring Security's entry point sets
     * it for a request the filter chain refuses; this covers the case a handler refuses after being admitted.
     */
    @ExceptionHandler(UnauthorizedError.class)
    public ResponseEntity<ApiError> unauthorized(UnauthorizedError error) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
            .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
            .contentType(MediaType.APPLICATION_JSON)
            .body(ApiError.of(error.getMessage()));
    }

    /**
     * The caller is known and lacks a role this operation requires.
     *
     * <p>Not collapsed into the 401: a caseworker whose token has simply expired needs to re-authenticate,
     * and one without the admin role never will succeed however often they do.
     *
     * <p>Logged as {@code authz.denied} with the caller's subject and the path, as a refusal by the chain is
     * (audit plan, decision 12). The message is not logged: it is the domain's sentence, not an identifier.
     */
    @ExceptionHandler(ForbiddenError.class)
    public ResponseEntity<ApiError> forbidden(ForbiddenError error, HttpServletRequest request) {
        SecurityEvents.denied(request.getRequestURI(), SecurityEvents.DOMAIN_RULE);
        return ResponseEntity.status(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
            .body(ApiError.of(error.getMessage()));
    }

    /**
     * The request is well-formed and permitted, and the current state of the data forbids it.
     *
     * <p>409 rather than 400 because there is nothing in the payload to correct: it would succeed unchanged
     * once the conflicting data is gone.
     */
    @ExceptionHandler(GazetteRefusal.class)
    public ResponseEntity<GazetteError> gazette(GazetteRefusal error) {
        return ResponseEntity.status(error.code()
            == GazetteRefusal.Code.GAZETTE_UNAVAILABLE
                ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.CONFLICT).body(GazetteError.from(error));
    }

    /**
     * A document preview that was not produced, under its failure's own status and fixed body.
     *
     * <p>422 for a document that cannot be rendered or reached a limit, 503 for a converter that is not there, 429
     * with {@code Retry-After} for a pod with no conversion permit free. Nothing of the failure's cause reaches the
     * body, because {@link PreviewError} carries none.
     *
     * <p><strong>The JSON type is set, not negotiated.</strong> A preview client asks for {@code application/pdf},
     * and a negotiated body would find no converter for that and lose the refusal; a preset type is written as is.
     * {@code no-store} because the answer is about one document at one moment.
     */
    @ExceptionHandler(PreviewError.class)
    public ResponseEntity<DocumentPreviewError> preview(PreviewError error) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(error.failure().status())
            .contentType(MediaType.APPLICATION_JSON)
            .cacheControl(CacheControl.noStore());
        error.retryAfter().ifPresent(wait -> response.header(HttpHeaders.RETRY_AFTER, wholeSeconds(wait)));
        return response.body(DocumentPreviewError.from(error));
    }

    /**
     * {@code Retry-After}'s delay-seconds: a whole number, rounded up so a client never retries early.
     */
    private static String wholeSeconds(Duration wait) {
        long seconds = wait.getSeconds() + (wait.getNano() > 0 ? 1 : 0);
        return Long.toString(Math.max(1, seconds));
    }

    /**
     * A refused deletion request: a 409 carrying the typed {@code code} as well as the words, so Admin can say what
     * to resolve without parsing prose. More specific than {@link ConflictError}, so Spring picks this one.
     * {@code no-store}, as the deletion routes' other answers are.
     */
    @ExceptionHandler(DeletionConflictError.class)
    public ResponseEntity<DeletionError> deletion(DeletionConflictError error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
            .cacheControl(CacheControl.noStore()).body(DeletionError.from(error));
    }

    /**
     * A refused document deletion request: the same shape as {@link #deletion}, with the document refusal's code.
     * More specific than {@link ConflictError}, so Spring picks this one; {@code no-store}, as the route's other
     * answers are.
     */
    @ExceptionHandler(DocumentDeletionConflictError.class)
    public ResponseEntity<DocumentDeletionError> documentDeletion(DocumentDeletionConflictError error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
            .cacheControl(CacheControl.noStore()).body(DocumentDeletionError.from(error));
    }

    /**
     * A write that raced a deletion request's admission and was refused by V49's trigger at commit: the same 404, in
     * the same words, that the fence gives a writer that asked first. Anything else is rethrown unchanged, so it keeps
     * the framework's own 500.
     */
    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    public ResponseEntity<ApiError> fencedAtCommit(RuntimeException failure) {
        if (!DeletionFence.refusedByTrigger(failure)) {
            throw failure;
        }
        return notFound(new NotFoundError(DeletionFence.NOT_FOUND));
    }

    /** A draft write the draft's state forbids: fixed words and the code a client branches on. */
    @ExceptionHandler(CitizenDraftConflictError.class)
    public ResponseEntity<DraftError> draftConflict(CitizenDraftConflictError error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
            .body(DraftError.from(error));
    }

    /**
     * A refused staff retry of a citizen's evidence (plan 20261214-citizen-5a): 409 with the code and fixed words. More
     * specific than {@link ConflictError}, so Spring picks this one.
     */
    @ExceptionHandler(CitizenEvidenceRetryError.class)
    public ResponseEntity<CitizenEvidenceError> citizenEvidence(CitizenEvidenceRetryError error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
            .body(CitizenEvidenceError.from(error));
    }

    /**
     * A citizen document operation refused with a fixed code (plan 20261214-citizen-5a): its own status, fixed words,
     * never the file's name, size or bytes.
     */
    @ExceptionHandler(CitizenDocumentError.class)
    public ResponseEntity<DocumentError> citizenDocument(CitizenDocumentError error) {
        return ResponseEntity.status(error.refusal().status()).cacheControl(CacheControl.noStore())
            .contentType(MediaType.APPLICATION_JSON).body(DocumentError.from(error));
    }

    /** Words of a submit refused for want of an acceptable payment; the reason is not told. */
    public static final String PAYMENT_REQUIRED = "We could not find a payment for this application.";

    /** A submit with no acceptable payment: 402, fixed words, nothing about the payment. */
    @ExceptionHandler(PaymentRefusedException.class)
    public ResponseEntity<ApiError> paymentRefused(PaymentRefusedException error) {
        return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED).cacheControl(CacheControl.noStore())
            .body(ApiError.of(PAYMENT_REQUIRED));
    }

    /** A submit the environment cannot take yet (creation off, or no payment gate): 503, citizen-safe words. */
    @ExceptionHandler({CitizenSubmitUnavailableError.class, PaymentGateUnavailableException.class})
    public ResponseEntity<ApiError> submitUnavailable(RuntimeException error) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
            .body(ApiError.of(CitizenSubmitUnavailableError.WORDS));
    }

    /** A payment that cannot be started or read now: 503, the one fixed sentence, never why. */
    @ExceptionHandler(CitizenPaymentUnavailableError.class)
    public ResponseEntity<ApiError> paymentUnavailable(CitizenPaymentUnavailableError error) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).cacheControl(CacheControl.noStore())
            .body(ApiError.of(CitizenPaymentUnavailableError.WORDS));
    }

    @ExceptionHandler(ConflictError.class)
    public ResponseEntity<ApiError> conflict(ConflictError error) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiError.of(error.getMessage(), error.errors()));
    }

    /**
     * The request is fine and the record it is about is missing something the operation needs.
     *
     * <p>422 rather than 409 or 400, and the argument is on {@link IncompleteDataError}: there is nothing in the
     * payload to correct and nothing that will change by retrying, because the missing value is a column of the
     * stored record. The fields are published exactly as a 400's are -- they are what lets a client say which
     * column is empty rather than "something went wrong".
     */
    @ExceptionHandler(IncompleteDataError.class)
    public ResponseEntity<ApiError> incompleteData(IncompleteDataError error) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
            .body(ApiError.of(error.getMessage(), error.errors()));
    }

    /**
     * A service this one depends on refused or could not answer.
     *
     * <p>502 rather than 500, so the answer names where the failure was: this service worked and its dependency
     * did not. The message is the domain's own composed text, because an outbound client's exception message
     * contains its dependency's response -- the point {@link #unreadableBody()} makes about the framework's
     * messages, with more at stake.
     *
     * <p>JSON is preset, as the 404 explains: a document store that will not return a preview's original is this,
     * and the cftlib preview journey found it answered 500 once negotiated against {@code application/pdf}.
     */
    @ExceptionHandler(UpstreamFailureError.class)
    public ResponseEntity<ApiError> upstreamFailure(UpstreamFailureError error) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).contentType(MediaType.APPLICATION_JSON)
            .body(ApiError.of(error.getMessage()));
    }

    /**
     * A request body that is not readable at all -- absent, truncated, or not a JSON object.
     *
     * <p>Spring already answers 400 for this, so what is added is the SHAPE: without it a caseworker client
     * gets {@link ApiError} for every refusal this service reasons about and Boot's default error attributes for
     * the one refusal it does not, which means two things to parse for the same status.
     *
     * <p><strong>The reference gets this wrong, and the difference is deliberate.</strong> Its body parser
     * raises an error {@code errorHandler()} does not recognise, so it falls to the catch-all and an unparseable
     * body is answered 500 -- a client error reported as a server error, which sends whoever is paged looking at
     * this service. Mapping the one framework signal narrowly fixes that without reintroducing the catch-all,
     * whose own problems are set out below.
     *
     * <p><strong>The framework's message is deliberately not echoed.</strong> It quotes the offending payload
     * and names Java types, and this body is rendered by whatever is on the other end. A caller who sent
     * unparseable JSON does not need to be told what they sent.
     *
     * <p>Note the narrowness: this is a body that could not be turned into an object at all. A body that parses
     * and then says something unacceptable is a {@link InvalidInputError} from the ported schema, with the
     * failure attributed to its field, which is the answer a form can render.
     *
     * <p>The exception is not taken as a parameter, which is how the paragraph above is enforced rather than
     * merely intended: there is nothing of it to leak into the answer.
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> unreadableBody() {
        return ResponseEntity.badRequest().body(ApiError.of("Request body is missing or is not valid JSON"));
    }

    /**
     * A file over the upload limit.
     *
     * <p>Translated into the domain's own refusal rather than answered from here, so the message a caller reads is
     * the policy's -- derived from {@link uk.gov.hmcts.reform.deedpoll.domain.documents.UploadPolicy#MAX_UPLOAD_BYTES}
     * and identical to the one the sibling web app's form gives -- and attributed to the file input a form renders
     * it against. The reference records three defects that fell into the trap this avoids: the transport's own
     * rejection is not a domain error, so unwrapped it reaches the error layer unrecognised and becomes a 500,
     * telling a caseworker the server has broken when in fact their file was too big.
     *
     * <p><strong>It has to live here rather than on the controller, and that is not a stylistic choice.</strong>
     * The exception is raised while the request is being resolved as multipart, which happens before a handler
     * method is selected -- so there is no handler for a controller-local {@code @ExceptionHandler} to be found
     * on, and only a {@code @ControllerAdvice} is consulted. A handler written next to the upload route would
     * compile, never fire, and answer 500.
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<?> uploadTooLarge(HttpServletRequest request) {
        if (citizen(request)) {
            // A citizen's limit is 7 MB, not the staff 25 MB, and their refusals carry a code.
            return citizenDocument(new CitizenDocumentError(CitizenDocumentRefusal.DOCUMENT_TOO_LARGE));
        }
        return uploadTooLarge();
    }

    /** The staff answer to an over-size file. */
    public ResponseEntity<ApiError> uploadTooLarge() {
        return invalidInput(UploadPolicy.uploadLimitRejection("LIMIT_FILE_SIZE"));
    }

    private static boolean citizen(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return path.startsWith("/citizen/");
    }

    /**
     * A multipart request that could not be parsed at all -- no {@code boundary} parameter, a body truncated by a
     * dropped connection, a malformed part header.
     *
     * <p><strong>Without this the size limit above is the only multipart refusal that is a 400, and every other
     * one is a 500.</strong> {@link MaxUploadSizeExceededException} is a subclass of
     * {@link org.springframework.web.multipart.MultipartException}, and the parent is a
     * {@code NestedRuntimeException} rather than an {@code ErrorResponse} or a {@code ServletException} -- so it
     * appears nowhere in {@code DefaultHandlerExceptionResolver}'s chain, and {@code ResponseEntityExceptionHandler}
     * is deliberately not extended here. Nothing else in the service handles it. That is exactly the trap the
     * javadoc above says this class exists to avoid: a client error reported as a server error, which sends
     * whoever is paged looking at this service. A caller aborting an upload mid-body is ordinary and would
     * otherwise page on-call.
     *
     * <p>Registered alongside the subclass rather than instead of it, and the ordering needs no care: Spring
     * resolves the most specific {@code @ExceptionHandler} by exception-hierarchy depth, so an over-size file
     * still gets the size message and only the unparseable ones reach here.
     *
     * <p>The exception is not taken as a parameter, for the reason {@link #unreadableBody()} gives: the
     * framework's message quotes the offending request, and this body is rendered by whatever is on the other
     * end. The policy's own wording is used instead, attributed to the file input a form renders it against.
     */
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<ApiError> unreadableMultipart() {
        return invalidInput(UploadPolicy.uploadLimitRejection(UploadPolicy.UNREADABLE_UPLOAD));
    }

    /**
     * A query or path parameter that will not convert -- an unknown enum member, or a repeated parameter.
     *
     * <p>Spring already answers 400 for this, so what is added is the attribution: which parameter was wrong.
     * The reference makes the same point about the endpoint it bit on, {@code field-rules}, where the prototype
     * cast an unvalidated {@code type} and {@code ?type=nonsense} fell through the rule matrix to answer 200
     * with the rules for no type at all -- a wrong answer presented as a right one.
     *
     * <p>The rejected value is deliberately not echoed. It is caller-supplied text and this body is rendered
     * by whatever is on the other end; naming the parameter is what makes the error actionable, and repeating
     * the value adds nothing the caller does not already have.
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> unconvertibleParameter(MethodArgumentTypeMismatchException error) {
        FieldError field = new FieldError(error.getName(), "is not a valid value for this parameter");
        return ResponseEntity.badRequest().body(ApiError.of(ApiError.INVALID_PARAMETER, List.of(field)));
    }

    /**
     * A required request header the caller did not send.
     *
     * <p>Spring already answers 400 for this, so what is added is the shape and the attribution -- the same two
     * things {@link #unreadableBody()} and {@link #unconvertibleParameter} add, and for the same reason: without
     * it a client gets {@link ApiError} for every refusal this service reasons about and a {@code ProblemDetail}
     * for this one, which is two things to parse for one status.
     *
     * <p>Narrow on purpose. {@code MissingRequestHeaderException} is the only member of Spring's request-binding
     * family this handles, because it is the only one a route here can produce: one header is required anywhere in
     * the service -- the send's {@code Idempotency-Key} -- and nothing else is bound from a header at all.
     * Catching the parent {@code ServletRequestBindingException} would take in signals from paths that have their
     * own correct answers already.
     *
     * <p>The header is named because that is what makes the refusal actionable, and because a header name is the
     * caller's own contract rather than caller-supplied data -- unlike the value, which is not echoed, for the
     * reason {@link #unconvertibleParameter} gives.
     */
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiError> missingHeader(MissingRequestHeaderException error) {
        FieldError field = new FieldError(error.getHeaderName(), "is a required header for this operation");
        return ResponseEntity.badRequest().body(ApiError.of(ApiError.INVALID_PARAMETER, List.of(field)));
    }
}
