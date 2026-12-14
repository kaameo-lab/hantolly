package com.hantolly.api.service

import com.hantolly.core.LedgerAmount
import com.hantolly.metering.CustomerConfig
import com.hantolly.metering.IdempotencyGuard
import com.hantolly.metering.IdempotencyHasher
import com.hantolly.metering.IdempotentResponse
import com.hantolly.metering.MarginGroupBy
import com.hantolly.metering.MarginQuery
import com.hantolly.metering.MeteringService
import com.hantolly.metering.RateCommand
import com.hantolly.metering.RecordUsageCommand
import com.hantolly.metering.UsdMicros
import com.hantolly.model.CreditAmount
import com.hantolly.model.CustomerResponse
import com.hantolly.model.CustomerUpsertRequest
import com.hantolly.model.LlmUsageBatchRequest
import com.hantolly.model.LlmUsageBatchResponse
import com.hantolly.model.MarginQueryResponse
import com.hantolly.model.PricingRuleTypeDto
import com.hantolly.model.RateRequest
import com.hantolly.model.RateResponse
import com.hantolly.model.RevenueEventBatchRequest
import com.hantolly.model.RevenueEventBatchResponse
import com.hantolly.model.UsageReportRequest
import com.hantolly.model.UsageReportResponse
import com.hantolly.model.UsdMicroAmount
import org.springframework.stereotype.Service
import tools.jackson.databind.ObjectMapper
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@Service
class MeteringApplicationService(
    private val metering: MeteringService,
    private val idempotencyGuard: IdempotencyGuard,
    private val objectMapper: ObjectMapper,
) {
    fun upsertCustomer(
        tenantId: UUID,
        customerId: String,
        body: CustomerUpsertRequest,
    ): CustomerResponse {
        val saved =
            metering.upsertCustomer(
                tenantId = tenantId,
                customer =
                    CustomerConfig(
                        customerId = customerId,
                        planCode = body.planCode,
                        shortfallPolicy = body.shortfallPolicy,
                        arrearsLimit = body.arrearsLimit?.let { LedgerAmount(CreditAmount.parse(it).micros) },
                        settlementMethod = body.settlementMethod,
                    ),
            )
        return CustomerResponse(
            customerId = saved.customerId,
            planCode = saved.planCode,
            shortfallPolicy = saved.shortfallPolicy,
            arrearsLimit = saved.arrearsLimit?.let { CreditAmount(it.micros).toDecimalString() },
            settlementMethod = saved.settlementMethod,
        )
    }

    fun rate(
        tenantId: UUID,
        body: RateRequest,
    ): RateResponse {
        val result =
            metering.rate(
                RateCommand(
                    tenantId = tenantId,
                    feature = body.feature,
                    quantity = body.quantity,
                    usage = body.usage.map { it.toDomain() },
                    occurredAt = body.occurredAt?.toInstant(),
                ),
            )
        return RateResponse(
            feature = result.feature,
            rule = PricingRuleTypeDto.valueOf(result.ruleType.name),
            credits = CreditAmount(result.ratedCredits.micros).toDecimalString(),
            priceVersion = result.priceEffectiveFrom.atOffset(ZoneOffset.UTC),
            costUsd = UsdMicroAmount(result.totalCostUsd.micros).toDecimalString(),
            unpricedCalls = result.unpricedCalls,
            nodes = result.nodes.map { it.toResponse() },
        )
    }

    fun reportUsage(
        tenantId: UUID,
        idempotencyKey: String,
        body: UsageReportRequest,
    ): UsageReportResponse {
        val result =
            metering.recordUsage(
                RecordUsageCommand(
                    tenantId = tenantId,
                    idempotencyKey = idempotencyKey,
                    customerId = body.customerId,
                    feature = body.feature,
                    requestId = body.requestId,
                    memberId = body.memberId,
                    tags = body.tags,
                    quantity = body.quantity,
                    usage = body.usage.map { it.toDomain() },
                    occurredAt = body.occurredAt?.toInstant(),
                ),
            )
        return UsageReportResponse(
            usageEventId = result.usageEventId,
            requestId = result.requestId,
            feature = result.feature,
            rule = PricingRuleTypeDto.valueOf(result.ruleType.name),
            credits = CreditAmount(result.ratedCredits.micros).toDecimalString(),
            priceVersion = result.priceEffectiveFrom.atOffset(ZoneOffset.UTC),
            estRevenueMinor = result.estRevenueMinor,
            costUsd = UsdMicroAmount(result.totalCostUsd.micros).toDecimalString(),
            unpricedCalls = result.unpricedCalls,
            nodes = result.nodes.map { it.toResponse() },
        )
    }

    fun reportLlmUsage(
        tenantId: UUID,
        idempotencyKey: String,
        body: LlmUsageBatchRequest,
    ): LlmUsageBatchResponse {
        val requestHash = IdempotencyHasher.sha256(objectMapper.writeValueAsString(body))
        val execution =
            idempotencyGuard.execute(
                tenantId = tenantId,
                key = idempotencyKey,
                endpoint = "POST /api/v1/llm-usage",
                requestHash = requestHash,
            ) {
                val batch = metering.recordLlmUsageBatch(tenantId, body.events.map { it.toDomain() })
                val dto =
                    LlmUsageBatchResponse(
                        accepted = batch.accepted,
                        duplicates = batch.duplicates,
                        totalCostUsd = UsdMicroAmount(batch.totalCostUsd.micros).toDecimalString(),
                        unpricedCalls = batch.unpricedCalls,
                    )
                IdempotentResponse(200, objectMapper.writeValueAsString(dto))
            }
        return objectMapper.readValue(execution.response.bodyJson, LlmUsageBatchResponse::class.java)
    }

    fun reportRevenueEvents(
        tenantId: UUID,
        idempotencyKey: String,
        body: RevenueEventBatchRequest,
    ): RevenueEventBatchResponse {
        val requestHash = IdempotencyHasher.sha256(objectMapper.writeValueAsString(body))
        val execution =
            idempotencyGuard.execute(
                tenantId = tenantId,
                key = idempotencyKey,
                endpoint = "POST /api/v1/revenue-events",
                requestHash = requestHash,
            ) {
                val batch = metering.recordRevenueEventBatch(tenantId, body.events.map { it.toDomain() })
                val dto = RevenueEventBatchResponse(accepted = batch.accepted, duplicates = batch.duplicates)
                IdempotentResponse(200, objectMapper.writeValueAsString(dto))
            }
        return objectMapper.readValue(execution.response.bodyJson, RevenueEventBatchResponse::class.java)
    }

    fun queryMargin(
        tenantId: UUID,
        from: OffsetDateTime,
        to: OffsetDateTime,
        group: String,
        feature: String?,
        customerId: String?,
        memberId: String?,
    ): MarginQueryResponse {
        val groupBy = MarginGroupBy.parse(group)
        val report =
            metering.queryMargin(
                MarginQuery(
                    tenantId = tenantId,
                    from = from.toInstant(),
                    to = to.toInstant(),
                    groupBy = groupBy,
                    feature = feature,
                    customerId = customerId,
                    memberId = memberId,
                ),
            )
        return MarginQueryResponse(
            groupBy = groupBy.label,
            from = from,
            to = to,
            rows = report.rows.map { it.toResponse() },
            displayExchangeRates = report.displayExchangeRates.map { it.toResponse() },
        )
    }
}
