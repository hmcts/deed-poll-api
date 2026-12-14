package uk.gov.hmcts.reform.deedpoll.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The published document's citizen operations, from the whole context. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OpenAPICitizenSecurityTest extends AbstractPostgresContainerTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;

    private JsonNode document() throws Exception {
        return json.readTree(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn()
            .getResponse().getContentAsString());
    }

    @Test
    @DisplayName("the eleven citizen operations need CitizenAuthorization and ServiceAuthorization together")
    void citizenOperationsNeedBothCredentials() throws Exception {
        JsonNode document = document();
        List<String> published = new ArrayList<>();
        for (Map.Entry<String, JsonNode> path : document.path("paths").properties()) {
            if (!path.getKey().startsWith("/citizen/")) {
                continue;
            }
            for (Map.Entry<String, JsonNode> operation : path.getValue().properties()) {
                published.add(operation.getKey().toUpperCase(Locale.ROOT) + " " + path.getKey());
                JsonNode security = operation.getValue().path("security");
                assertThat(security).as(path.getKey()).hasSize(1);
                assertThat(security.get(0).has("CitizenAuthorization")).isTrue();
                assertThat(security.get(0).has("ServiceAuthorization")).isTrue();
                assertThat(security.get(0).has("bearerAuth")).as("the staff bearer is not the citizen's").isFalse();
                assertThat(operation.getValue().path("responses").has("401")).isTrue();
                assertThat(operation.getValue().path("responses").has("403")).isTrue();
                assertThat(operation.getValue().path("responses").has("429")).as("rate limited").isTrue();
            }
        }
        assertThat(published).containsExactlyInAnyOrder("POST /citizen/applications", "GET /citizen/applications",
            "GET /citizen/applications/{id}", "PATCH /citizen/applications/{id}",
            "DELETE /citizen/applications/{id}", "POST /citizen/applications/{id}/submit",
            "POST /citizen/applications/{id}/payment", "GET /citizen/applications/{id}/payment",
            "POST /citizen/applications/{id}/documents", "GET /citizen/applications/{id}/documents",
            "DELETE /citizen/applications/{id}/documents/{documentId}");

        JsonNode submit = document.path("paths").path("/citizen/applications/{id}/submit").path("post");
        for (String code : List.of("200", "201", "400", "402", "404", "409", "503")) {
            assertThat(submit.path("responses").has(code)).as("submit publishes " + code).isTrue();
        }
        JsonNode payment = document.path("paths").path("/citizen/applications/{id}/payment");
        for (String code : List.of("200", "201", "404", "503")) {
            assertThat(payment.path("post").path("responses").has(code)).as("start publishes " + code).isTrue();
        }
        for (String code : List.of("200", "404", "503")) {
            assertThat(payment.path("get").path("responses").has(code)).as("status publishes " + code).isTrue();
        }
        assertThat(payment.path("post").has("requestBody")).as("start takes no body").isFalse();

        JsonNode schemes = document.path("components").path("securitySchemes");
        assertThat(schemes.path("CitizenAuthorization").path("scheme").asText()).isEqualTo("bearer");
        assertThat(schemes.path("ServiceAuthorization").path("in").asText()).isEqualTo("header");
        assertThat(schemes.path("ServiceAuthorization").path("name").asText()).isEqualTo("ServiceAuthorization");
    }

    @Test
    @DisplayName("the document routes publish every refusal, create TOO_MANY_DRAFTS, and the retry is staff")
    void evidenceContractIsPublished() throws Exception {
        JsonNode paths = document().path("paths");
        JsonNode documents = paths.path("/citizen/applications/{id}/documents");
        for (String code : List.of("200", "201", "400", "404", "409", "503")) {
            assertThat(documents.path("post").path("responses").has(code)).as("upload publishes " + code).isTrue();
        }
        String upload = documents.path("post").toString();
        for (String refusal : List.of("DOCUMENT_TYPE", "DOCUMENT_TOO_LARGE", "DOCUMENT_CONTENT", "DOCUMENT_EMPTY",
            "DOCUMENT_LIMIT_FIELD", "DOCUMENT_LIMIT_DRAFT", "DOCUMENT_LIMIT_CITIZEN", "DOCUMENT_CAPACITY",
            "OPERATION_REUSED", "DOCUMENT_UPLOAD_UNAVAILABLE")) {
            assertThat(upload).as("upload names " + refusal).contains(refusal);
        }
        for (String code : List.of("200", "404", "503")) {
            assertThat(documents.path("get").path("responses").has(code)).as("list publishes " + code).isTrue();
        }
        JsonNode remove = paths.path("/citizen/applications/{id}/documents/{documentId}").path("delete");
        for (String code : List.of("204", "404", "503")) {
            assertThat(remove.path("responses").has(code)).as("remove publishes " + code).isTrue();
        }

        JsonNode create = paths.path("/citizen/applications").path("post").path("responses");
        assertThat(create.has("201")).isTrue();
        assertThat(create.path("409").path("description").asText()).contains("TOO_MANY_DRAFTS");

        JsonNode retry = paths.path("/caseworker/citizen-evidence/{id}/retry").path("post");
        assertThat(retry.isMissingNode()).as("the staff retry is published").isFalse();
        assertThat(retry.path("security").toString()).doesNotContain("CitizenAuthorization");
        for (String code : List.of("200", "403", "404", "409")) {
            assertThat(retry.path("responses").has(code)).as("retry publishes " + code).isTrue();
        }
        assertThat(retry.path("responses").path("409").path("description").asText())
            .contains("NEEDS_INVESTIGATION").contains("NOT_NEEDING_ATTENTION");
        assertThat(retry.has("requestBody")).as("retry takes no body").isFalse();
    }

    @Test
    @DisplayName("the list publishes include, its 400 and the dashboard's properties; delete publishes HOLDS_PAYMENT")
    void dashboardContractIsPublished() throws Exception {
        JsonNode document = document();
        JsonNode list = document.path("paths").path("/citizen/applications").path("get");
        JsonNode include = null;
        for (JsonNode parameter : list.path("parameters")) {
            if ("include".equals(parameter.path("name").asText())) {
                include = parameter;
            }
        }
        assertThat(include).as("include is published").isNotNull();
        assertThat(include.path("in").asText()).isEqualTo("query");
        assertThat(include.path("required").asBoolean(false)).isFalse();
        assertThat(include.path("schema").path("enum").toString()).isEqualTo("[\"submitted\"]");
        assertThat(list.path("responses").has("400")).isTrue();
        assertThat(list.path("description").asText()).contains("at most 100");

        JsonNode summary = document.path("components").path("schemas").path("ApplicationSummaryResponse");
        List<String> properties = new ArrayList<>();
        summary.path("properties").fieldNames().forEachRemaining(properties::add);
        assertThat(properties).containsExactlyInAnyOrder("id", "kind", "title", "status", "action", "started_at",
            "updated_at", "expires_at", "submitted_at", "reference", "deletable", "paid", "next_step");
        for (String nullable : List.of("kind", "title", "started_at", "updated_at", "expires_at", "submitted_at",
            "reference")) {
            assertThat(nullable(summary.path("properties").path(nullable))).as(nullable + " is nullable").isTrue();
        }
        for (String required : List.of("id", "status", "action", "deletable", "paid")) {
            assertThat(nullable(summary.path("properties").path(required))).as(required + " is never null")
                .isFalse();
        }
        JsonNode nextStep = summary.path("properties").path("next_step");
        assertThat(nullable(nextStep) || nextStep.toString().contains("\"null\""))
            .as("next_step is nullable: " + nextStep).isTrue();
        assertThat(nextStep.toString()).contains("#/components/schemas/CitizenNextStep");
        assertThat(summary.path("required").toString()).doesNotContain("next_step");
        JsonNode step = document.path("components").path("schemas").path("CitizenNextStep");
        List<String> stepProperties = new ArrayList<>();
        step.path("properties").fieldNames().forEachRemaining(stepProperties::add);
        assertThat(stepProperties).as("no count, percentile or date").containsExactlyInAnyOrder("usual_days",
            "longer_than_usual");
        assertThat(step.path("required").toString()).contains("usual_days").contains("longer_than_usual");
        assertThat(step.path("properties").path("usual_days").path("description").asText()).contains("rounded up");
        assertThat(step.path("properties").path("usual_days").path("minimum").asInt()).isEqualTo(1);
        assertThat(step.path("properties").path("longer_than_usual").path("description").asText())
            .contains("usual_days");
        assertThat(step.toString().toLowerCase(Locale.ROOT)).doesNotContain("count");
        List<String> statuses = new ArrayList<>();
        summary.path("properties").path("status").path("enum").forEach(value -> statuses.add(value.asText()));
        assertThat(statuses).containsExactly(java.util.Arrays.stream(
            uk.gov.hmcts.reform.deedpoll.domain.citizen.CitizenApplicationStatus.values()).map(Enum::name)
            .toArray(String[]::new));
        assertThat(summary.path("properties").path("action").path("enum").toString())
            .isEqualTo("[\"CONTINUE\",\"NONE\"]");

        JsonNode delete = document.path("paths").path("/citizen/applications/{id}").path("delete");
        for (String code : List.of("204", "404", "409")) {
            assertThat(delete.path("responses").has(code)).as("delete publishes " + code).isTrue();
        }
        assertThat(delete.path("responses").has("503")).as("a failed GOV.UK Pay read is the 409").isFalse();
        JsonNode conflict = delete.path("responses").path("409");
        assertThat(conflict.path("description").asText()).contains("HOLDS_PAYMENT");
        assertThat(conflict.toString()).contains("#/components/schemas/DraftError");
        assertThat(document.path("components").path("schemas").path("DraftError").path("properties").path("code")
            .path("enum").toString()).contains("HOLDS_PAYMENT");
    }

    @Test
    @DisplayName("the citizen upload publishes its multipart body, the two field names and a required key")
    void citizenUploadBodyIsPublished() throws Exception {
        JsonNode upload = document().path("paths").path("/citizen/applications/{id}/documents").path("post");
        JsonNode form = upload.path("requestBody").path("content").path("multipart/form-data").path("schema");
        assertThat(upload.path("requestBody").path("required").asBoolean(false)).isTrue();
        assertThat(form.path("properties").path("file").path("format").asText()).isEqualTo("binary");
        List<String> fields = new ArrayList<>();
        form.path("properties").path("field").path("enum").forEach(value -> fields.add(value.asText()));
        assertThat(fields).containsExactly(java.util.Arrays.stream(
            uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField.values())
            .map(uk.gov.hmcts.reform.deedpoll.domain.staging.EvidenceField::wireName).toArray(String[]::new));
        assertThat(form.path("required").toString()).contains("file").contains("field");
        boolean keyRequired = false;
        for (JsonNode parameter : upload.path("parameters")) {
            if ("Idempotency-Key".equals(parameter.path("name").asText())) {
                keyRequired = parameter.path("required").asBoolean(false);
            }
        }
        assertThat(keyRequired).as("Idempotency-Key is published required").isTrue();
    }

    /**
     * OpenAPI 3.1 states null as a member of the type array; 3.0 as {@code nullable}.
     */
    private static boolean nullable(JsonNode schema) {
        if (schema.path("nullable").asBoolean(false)) {
            return true;
        }
        for (JsonNode type : schema.path("type")) {
            if ("null".equals(type.asText())) {
                return true;
            }
        }
        return false;
    }

    @Test
    @DisplayName("no staff operation takes the citizen's credentials")
    void staffOperationsDoNot() throws Exception {
        for (Map.Entry<String, JsonNode> path : document().path("paths").properties()) {
            if (path.getKey().startsWith("/citizen/")) {
                continue;
            }
            assertThat(path.getValue().toString()).as(path.getKey()).doesNotContain("CitizenAuthorization");
        }
    }
}
