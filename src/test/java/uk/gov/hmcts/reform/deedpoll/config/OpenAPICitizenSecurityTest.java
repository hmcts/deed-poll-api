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
    @DisplayName("the eight citizen operations need CitizenAuthorization and ServiceAuthorization together")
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
            "POST /citizen/applications/{id}/payment", "GET /citizen/applications/{id}/payment");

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
