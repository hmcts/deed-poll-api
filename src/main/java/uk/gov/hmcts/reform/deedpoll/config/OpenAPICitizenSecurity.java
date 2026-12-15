package uk.gov.hmcts.reform.deedpoll.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Publishes the citizen operations' credentials: {@code CitizenAuthorization}, the citizen's own IDAM bearer, and the
 * calling service's {@code ServiceAuthorization} header, **both** on every {@code /citizen/**} operation
 * ({@code SecurityConfiguration.citizenFilterChain}). One requirement object naming both schemes means both are
 * needed, which is what the chain enforces; the document's global requirement (a staff bearer) would describe a
 * credential the citizen chain never reads.
 *
 * <p>The chain's 401 and 403 are published too, since a filter answers them and springdoc cannot see it.
 */
@Configuration
public class OpenAPICitizenSecurity {

    /**
     * The citizen's IDAM access token, for the {@code deed-poll-web} client.
     */
    public static final String CITIZEN_AUTHORIZATION = "CitizenAuthorization";

    /**
     * The calling service's S2S token; only {@code deed_poll_web} is admitted.
     */
    public static final String SERVICE_AUTHORIZATION = "ServiceAuthorization";

    static final String CITIZEN_PREFIX = "/citizen/";

    @Bean
    public OpenApiCustomizer citizenSecurityCustomizer() {
        return openApi -> {
            if (openApi.getPaths() == null) {
                return;
            }
            boolean any = false;
            for (var path : openApi.getPaths().entrySet()) {
                if (!path.getKey().startsWith(CITIZEN_PREFIX)) {
                    continue;
                }
                any = true;
                for (Operation operation : path.getValue().readOperationsMap().values()) {
                    operation.setSecurity(List.of(new SecurityRequirement()
                        .addList(CITIZEN_AUTHORIZATION).addList(SERVICE_AUTHORIZATION)));
                    operation.getResponses().computeIfAbsent("401", code -> new ApiResponse().description(
                        "No service token, no citizen bearer, or a bearer for another client."));
                    operation.getResponses().computeIfAbsent("403", code -> new ApiResponse().description(
                        "The calling service is not deed_poll_web."));
                }
            }
            if (any) {
                registerSchemes(openApi);
            }
        };
    }

    private static void registerSchemes(OpenAPI openApi) {
        if (openApi.getComponents() == null) {
            openApi.components(new io.swagger.v3.oas.models.Components());
        }
        openApi.getComponents()
            .addSecuritySchemes(CITIZEN_AUTHORIZATION, new SecurityScheme()
                .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")
                .description("The citizen's own IDAM access token, issued to the deed-poll-web client. Its userinfo "
                    + "uid owns the drafts. A staff token is refused."))
            .addSecuritySchemes(SERVICE_AUTHORIZATION, new SecurityScheme()
                .type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER).name("ServiceAuthorization")
                .description("The calling service's S2S token, as 'Bearer <token>'. Only deed_poll_web is admitted; "
                    + "another service is 403."));
    }
}
