package com.hantolly.api.controller

import com.hantolly.api.auth.ApiKeyScope
import com.hantolly.api.auth.requireIdempotencyKey
import com.hantolly.api.auth.requirePrincipal
import com.hantolly.api.service.MeteringApplicationService
import com.hantolly.model.LlmUsageBatchRequest
import com.hantolly.model.LlmUsageBatchResponse
import com.hantolly.model.RateRequest
import com.hantolly.model.RateResponse
import com.hantolly.model.RevenueEventBatchRequest
import com.hantolly.model.RevenueEventBatchResponse
import com.hantolly.model.UsageReportRequest
import com.hantolly.model.UsageReportResponse
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.RestController

@RestController
class ApiV1MeteringController(
    private val meteringApplicationService: MeteringApplicationService,
) : ApiV1MeteringApi {
    override fun rate(
        request: HttpServletRequest,
        body: RateRequest,
    ): RateResponse {
        val principal = request.requirePrincipal(ApiKeyScope.SERVER)
        return meteringApplicationService.rate(principal.tenantId, body)
    }

    override fun reportUsage(
        request: HttpServletRequest,
        body: UsageReportRequest,
    ): UsageReportResponse {
        val principal = request.requirePrincipal(ApiKeyScope.SERVER)
        return meteringApplicationService.reportUsage(principal.tenantId, request.requireIdempotencyKey(), body)
    }

    override fun reportLlmUsage(
        request: HttpServletRequest,
        body: LlmUsageBatchRequest,
    ): LlmUsageBatchResponse {
        val principal = request.requirePrincipal(ApiKeyScope.SERVER)
        return meteringApplicationService.reportLlmUsage(principal.tenantId, request.requireIdempotencyKey(), body)
    }

    override fun reportRevenueEvents(
        request: HttpServletRequest,
        body: RevenueEventBatchRequest,
    ): RevenueEventBatchResponse {
        val principal = request.requirePrincipal(ApiKeyScope.SERVER)
        return meteringApplicationService.reportRevenueEvents(principal.tenantId, request.requireIdempotencyKey(), body)
    }
}
