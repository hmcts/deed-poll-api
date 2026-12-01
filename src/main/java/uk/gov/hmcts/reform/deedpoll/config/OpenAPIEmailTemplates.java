package uk.gov.hmcts.reform.deedpoll.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import org.springdoc.core.customizers.OpenApiCustomizer;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import uk.gov.hmcts.reform.deedpoll.api.caseworker.controller.CaseworkerEmailController;
import uk.gov.hmcts.reform.deedpoll.notify.EmailTemplate;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Names the emails a caseworker may send, on the {@code {template}} token of the two operations that take one --
 * and says what the send's required {@code Idempotency-Key} header means.
 *
 * <p>The same problem {@link OpenAPIQueryParameters} solves, one parameter over: springdoc reflects the token as
 * an undescribed required string, because that is what {@code CaseworkerEmailController} declares it as -- so the
 * published document said a path token existed without saying a single value it accepts. A client generated from
 * it compiled and could only discover the keys by reading this service's source or by being 404'd.
 *
 * <p><strong>Generated from {@link EmailTemplate} rather than listed here, which is the point.</strong> A template
 * added to the enum appears in the document without this file being edited, so {@code deed-poll-admin}'s Email tab
 * sees a new email on the next contract refresh without a change of its own -- which is what that plan was written
 * to need. {@code EmailTemplate.keys()} is the same string the 404 names when a token matches nothing, so the
 * document and the refusal cannot disagree about what would have worked.
 *
 * <p><strong>A description and deliberately not an {@code enum} constraint.</strong> An enumerated path parameter
 * would become a closed union in a generated client, so adding a fifth template would stop old clients from
 * calling it and the {@code GET} that publishes availability -- which is where a tab is meant to learn what it may
 * send -- would be contradicted by the client's own types. The service's answer to an unknown token is a 404
 * naming the alternatives, and prose is what describes that honestly. It is the reasoning
 * {@link OpenAPIQueryParameters} gives for leaving the page size's cap out of {@code maximum}.
 *
 * <p><strong>The send's {@code Idempotency-Key} is described for a different reason: the header is published
 * without it, and a client cannot tell from that what value to put in it.</strong> springdoc reflects the
 * {@code @RequestHeader} faithfully -- {@code required: true}, {@code string/uuid} -- which says a UUID is
 * mandatory and says nothing at all about the one property that makes it work: <em>one compose journey, one
 * UUID, reused for every retry of that POST</em>. A client generating a fresh UUID per request satisfies every
 * published constraint and sends a second email on every double-click, which is precisely the behaviour the
 * header exists to prevent. So the rule goes in the document, where the consumer generating a client reads it.
 */
@Configuration
public class OpenAPIEmailTemplates {

    /** The send and the preview, as they appear in the document's paths. */
    private static final String SEND_PATH = CaseworkerEmailController.EMAILS_PATH
        + CaseworkerEmailController.SEND_MAPPING;
    private static final String PREVIEW_PATH = CaseworkerEmailController.EMAILS_PATH
        + CaseworkerEmailController.PREVIEW_MAPPING;

    /** The token both of them carry. */
    private static final String TEMPLATE_TOKEN = "template";

    @Bean
    public OpenApiCustomizer emailTemplateTokenCustomizer() {
        return openApi -> {
            String description = describedTemplates();
            for (String path : List.of(SEND_PATH, PREVIEW_PATH)) {
                emailOperation(openApi, path)
                    .forEach(operation -> describeParameter(operation, TEMPLATE_TOKEN, description));
            }
            // Only the send: a preview writes nothing, so there is nothing for a second one to duplicate and a key
            // required there would be a refusal a client could not act on.
            emailOperation(openApi, SEND_PATH)
                .forEach(operation -> describeParameter(
                    operation, CaseworkerEmailController.IDEMPOTENCY_KEY, describedIdempotencyKey()));
            emailOperation(openApi, SEND_PATH).forEach(operation -> {
                operation.getResponses().computeIfAbsent("409", key -> new ApiResponse())
                    .description("The email is not applicable, the request key conflicts, or a contradictory email "
                        + "is already owed. For CDAM forms, the case may be unlinked, its deed preparation "
                        + "unavailable or uncertain, or material case inputs changed during preparation. "
                        + "Retained deeds are never regenerated by retrying.");
                operation.getResponses().computeIfAbsent("502", key -> new ApiResponse())
                    .description("The forms template is unconfigured or the deed upload/attachment could not be "
                        + "confirmed. Its preparation is retained; review its storage outcome before retrying. "
                        + "No email is enqueued by an unconfirmed preparation.");
            });
        };
    }

    /**
     * Every operation on one of the two email paths.
     *
     * <p>All of them rather than the {@code POST} each carries today: a verb added to either path would otherwise
     * publish the token undescribed again, which is the state this class exists to leave behind.
     */
    private List<Operation> emailOperation(OpenAPI openApi, String path) {
        PathItem item = openApi.getPaths() == null ? null : openApi.getPaths().get(path);
        return item == null ? List.of() : item.readOperations();
    }

    /**
     * Describes the named parameter and touches nothing else -- not its schema and not whether it is required, so
     * nothing about how a client sends it changes.
     */
    private void describeParameter(Operation operation, String name, String description) {
        if (operation.getParameters() == null) {
            return;
        }
        operation.getParameters().stream()
            .filter(parameter -> name.equals(parameter.getName()))
            .forEach(parameter -> parameter.setDescription(description));
    }

    /**
     * The sentence, with one entry per template: the key a caller sends and the name a caseworker sees for it.
     */
    private String describedTemplates() {
        return "Which email. Matched exactly -- a near miss is a 404 naming what would have been accepted, "
            + "because this token is a value the caller read out of GET /caseworker/cases/{id}/emails. One of: "
            + entries() + ". That GET is also where a client learns which of them this case may have sent and "
            + "whether this environment can send it at all: a template it reports as inapplicable is a 409 here, "
            + "and an unprovisioned one fails at GOV.UK Notify.";
    }

    /**
     * What the header means, in the terms a client has to implement it in.
     *
     * <p>The three answers are stated because they are three different things for a caller to do: 200 with
     * {@code enqueued: false} is the retry succeeding, a 409 means the key has been reused for a different email
     * and the caseworker starts again, and a 400 means the header was missing or unparseable.
     */
    private String describedIdempotencyKey() {
        return "Which compose journey this send belongs to. One journey creates one UUID and sends it with every "
            + "retry of this POST -- a timed-out request, a double-click, a resubmit after a validation failure -- "
            + "and a later journey creates another: that is what lets one case be chased twice on purpose while a "
            + "double-click still sends one email. A repeat of the same key for the same case and the same content "
            + "answers 200 with the first receipt and enqueued=false; the same key with different content is a "
            + "409, because the header and the body then contradict each other; a missing or unparseable key is a "
            + "400 naming this header. Do not generate a fresh UUID per request -- that satisfies this schema and "
            + "loses the protection entirely.";
    }

    private String entries() {
        return Arrays.stream(EmailTemplate.values())
            .map(template -> template.key() + " (" + template.displayName() + ")")
            .collect(Collectors.joining(", "));
    }
}
