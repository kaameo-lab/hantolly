package com.hantolly.api.controller

import com.hantolly.model.DisplayExchangeRateResponse
import com.hantolly.model.DisplayExchangeRateUpsertRequest
import com.hantolly.model.ModelPriceResponse
import com.hantolly.model.ModelPriceUpsertRequest
import com.hantolly.model.PlanResponse
import com.hantolly.model.PlanUpsertRequest
import com.hantolly.model.PricingRuleResponse
import com.hantolly.model.PricingRuleUpsertRequest
import com.hantolly.model.ProblemDetailResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping

@Tag(name = "Admin Catalog", description = "ADMIN-scoped configuration for plans, feature pricing rules, and LLM USD cost catalogs")
@RequestMapping("/api/v1")
interface ApiV1AdminCatalogApi {
    @Operation(
        summary = "Upsert plan",
        description = "Creates or updates a tenant plan used for average revenue estimation and policy defaults (requires ADMIN key).",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Plan saved"),
        ApiResponse(
            responseCode = "403",
            description = "Forbidden scope",
            content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ProblemDetailResponse::class))],
        ),
    )
    @PutMapping("/plans/{code}")
    fun upsertPlan(
        @Parameter(hidden = true) request: HttpServletRequest,
        @Parameter(description = "Plan code", example = "personal") @PathVariable code: String,
        @RequestBody body: PlanUpsertRequest,
    ): PlanResponse

    @Operation(
        summary = "Upsert feature pricing rule",
        description =
            "Registers a versioned pricing rule " +
                "(FIXED_PER_REQUEST, QUANTITY_X_UNIT, or MODEL_TOKEN_RATES) effective from effectiveFrom.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Pricing rule version saved"),
        ApiResponse(
            responseCode = "400",
            description = "Invalid pricing rule or amount",
            content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ProblemDetailResponse::class))],
        ),
    )
    @PutMapping("/price-books/{feature}")
    fun upsertPricingRule(
        @Parameter(hidden = true) request: HttpServletRequest,
        @Parameter(description = "Feature identifier", example = "report.generate") @PathVariable feature: String,
        @RequestBody body: PricingRuleUpsertRequest,
    ): PricingRuleResponse

    @Operation(
        summary = "Upsert LLM model USD cost entry",
        description = "Registers versioned USD costs per 1,000,000 input/output/cache tokens for a tenant.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Model cost version saved"),
        ApiResponse(
            responseCode = "400",
            description = "Invalid USD amount",
            content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ProblemDetailResponse::class))],
        ),
    )
    @PutMapping("/model-price-books/{model}")
    fun upsertModelPrice(
        @Parameter(hidden = true) request: HttpServletRequest,
        @Parameter(description = "LLM model identifier", example = "large-model") @PathVariable model: String,
        @RequestBody body: ModelPriceUpsertRequest,
    ): ModelPriceResponse

    @Operation(
        summary = "Upsert display exchange rate",
        description =
            "Registers a versioned USD -> tenant-currency rate (minor units per 1 USD). " +
                "Used only to show LLM cost and net margin in the tenant's currency; recorded cost stays in USD.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Display exchange rate version saved"),
        ApiResponse(
            responseCode = "400",
            description = "Invalid rate",
            content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ProblemDetailResponse::class))],
        ),
    )
    @PutMapping("/display-exchange-rates")
    fun upsertDisplayExchangeRate(
        @Parameter(hidden = true) request: HttpServletRequest,
        @RequestBody body: DisplayExchangeRateUpsertRequest,
    ): DisplayExchangeRateResponse
}
