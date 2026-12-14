package com.hantolly.api.controller

import com.hantolly.model.LlmUsageBatchRequest
import com.hantolly.model.LlmUsageBatchResponse
import com.hantolly.model.ProblemDetailResponse
import com.hantolly.model.RateRequest
import com.hantolly.model.RateResponse
import com.hantolly.model.RevenueEventBatchRequest
import com.hantolly.model.RevenueEventBatchResponse
import com.hantolly.model.UsageReportRequest
import com.hantolly.model.UsageReportResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping

@Tag(
    name = "Metering & Rating",
    description =
        "SERVER-scoped endpoints for dry-run rating, idempotent usage reporting, " +
            "LLM cost events, and revenue calibration",
)
@RequestMapping("/api/v1")
interface ApiV1MeteringApi {
    @Operation(
        summary = "Dry-run credit and USD cost rating",
        description = "Calculates rated credits and USD cost without writing any records.",
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Rating computed"),
        ApiResponse(
            responseCode = "404",
            description = "Feature pricing rule or model token rate not found",
            content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ProblemDetailResponse::class))],
        ),
    )
    @PostMapping("/rate")
    fun rate(
        @Parameter(hidden = true) request: HttpServletRequest,
        @RequestBody body: RateRequest,
    ): RateResponse

    @Operation(
        summary = "Report request-end usage",
        description =
            "Idempotently records usage, rates credits against the effective pricing rule version, " +
                "and computes 3-tier LLM USD cost.",
        parameters = [
            Parameter(
                name = "Idempotency-Key",
                `in` = ParameterIn.HEADER,
                required = true,
                description = "Unique idempotency key for exact-once recording",
            ),
        ],
    )
    @ApiResponses(
        ApiResponse(responseCode = "200", description = "Usage recorded (or replayed identically)"),
        ApiResponse(
            responseCode = "409",
            description = "Idempotency key reused with a different payload",
            content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ProblemDetailResponse::class))],
        ),
    )
    @PostMapping("/usage")
    fun reportUsage(
        @Parameter(hidden = true) request: HttpServletRequest,
        @RequestBody body: UsageReportRequest,
    ): UsageReportResponse

    @Operation(
        summary = "Ingest standalone LLM cost events",
        description = "Idempotently records standalone LLM usage events (e.g. batch jobs) not tied to a credit-rated request.",
        parameters = [
            Parameter(
                name = "Idempotency-Key",
                `in` = ParameterIn.HEADER,
                required = true,
                description = "Unique idempotency key for this batch",
            ),
        ],
    )
    @PostMapping("/llm-usage")
    fun reportLlmUsage(
        @Parameter(hidden = true) request: HttpServletRequest,
        @RequestBody body: LlmUsageBatchRequest,
    ): LlmUsageBatchResponse

    @Operation(
        summary = "Ingest self-ledger revenue calibration events",
        description =
            "Idempotently records actual revenue deductions from a tenant's own ledger " +
                "to override plan-based revenue estimates by requestId.",
        parameters = [
            Parameter(
                name = "Idempotency-Key",
                `in` = ParameterIn.HEADER,
                required = true,
                description = "Unique idempotency key for this batch",
            ),
        ],
    )
    @PostMapping("/revenue-events")
    fun reportRevenueEvents(
        @Parameter(hidden = true) request: HttpServletRequest,
        @RequestBody body: RevenueEventBatchRequest,
    ): RevenueEventBatchResponse
}
