package com.hantolly.api.config

import io.swagger.v3.oas.models.Components
import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.info.Info
import io.swagger.v3.oas.models.info.License
import io.swagger.v3.oas.models.security.SecurityRequirement
import io.swagger.v3.oas.models.security.SecurityScheme
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class OpenApiConfig {
    @Bean
    fun hantollyOpenApi(): OpenAPI =
        OpenAPI()
            .info(
                Info()
                    .title("Hantolly Core API")
                    .version("v1")
                    .description(
                        "Metering, versioned pricing rules, LLM USD cost tracking, and margin analytics API. " +
                            "All credit and USD amounts use exact decimal strings (1/1,000,000 precision).",
                    ).license(
                        License()
                            .name("AGPL-3.0-only")
                            .url("https://www.gnu.org/licenses/agpl-3.0.html"),
                    ),
            ).components(
                Components().addSecuritySchemes(
                    BEARER_SCHEME,
                    SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("API Key (ht_live_...)"),
                ),
            ).addSecurityItem(SecurityRequirement().addList(BEARER_SCHEME))

    companion object {
        const val BEARER_SCHEME: String = "bearerAuth"
    }
}
