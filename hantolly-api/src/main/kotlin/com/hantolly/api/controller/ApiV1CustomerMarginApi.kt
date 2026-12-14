package com.hantolly.api.controller

import com.hantolly.model.CustomerResponse
import com.hantolly.model.CustomerUpsertRequest
import com.hantolly.model.MarginQueryResponse
import com.hantolly.model.ProblemDetailResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import java.time.OffsetDateTime

@Tag(name = "Customers & Margin", description = "SERVER-scoped customer plan assignment and grouped margin analytics")
@RequestMapping("/api/v1")
interface ApiV1CustomerMarginApi {
    @Operation(
        summary = "Upsert customer profile",
        description = "Assigns a plan and optional policy overrides to a customer.",
    )
    @PutMapping("/customers/{id}")
    fun upsertCustomer(
        @Parameter(hidden = true) request: HttpServletRequest,
        @Parameter(description = "Customer identifier", example = "user_kim") @PathVariable id: String,
        @RequestBody body: CustomerUpsertRequest,
    ): CustomerResponse

    @Operation(
        summary = "Query grouped margin",
        description =
            "Aggregates requests, credits, estimated revenue (with revenue_event overrides), " +
                "and USD LLM cost by feature, customer, plan, node, or tag:<key>.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Grouped margin report"),
        ApiResponse(
            responseCode = "400",
            description = "Invalid group or time range",
            content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ProblemDetailResponse::class))],
        ),
    )
    @GetMapping("/margin")
    fun queryMargin(
        @Parameter(hidden = true) request: HttpServletRequest,
        @Parameter(description = "Inclusive start timestamp (ISO-8601)", required = true) @RequestParam from: OffsetDateTime,
        @Parameter(description = "Exclusive end timestamp (ISO-8601)", required = true) @RequestParam to: OffsetDateTime,
        @Parameter(description = "Grouping dimension: feature, customer, plan, node, or tag:<key>")
        @RequestParam(defaultValue = "feature")
        group: String,
        @Parameter(description = "Optional feature filter") @RequestParam(required = false) feature: String?,
        @Parameter(description = "Optional customer filter")
        @RequestParam(name = "customer_id", required = false)
        customerId: String?,
        @Parameter(description = "Optional member filter")
        @RequestParam(name = "member_id", required = false)
        memberId: String?,
    ): MarginQueryResponse
}
