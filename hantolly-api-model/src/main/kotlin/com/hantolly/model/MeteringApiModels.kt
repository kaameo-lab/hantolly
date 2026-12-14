package com.hantolly.model

import java.time.OffsetDateTime
import java.util.UUID

enum class PricingRuleTypeDto {
    FIXED_PER_REQUEST,
    QUANTITY_X_UNIT,
    MODEL_TOKEN_RATES,
}

data class ModelTokenRateDto(
    val input: String,
    val output: String,
    val cacheRead: String = "0",
    val cacheWrite: String = "0",
)

data class PricingRuleUpsertRequest(
    val rule: PricingRuleTypeDto,
    val credits: String? = null,
    val creditsPerUnit: String? = null,
    val rates: Map<String, ModelTokenRateDto> = emptyMap(),
    val effectiveFrom: OffsetDateTime,
)

data class PricingRuleResponse(
    val feature: String,
    val rule: PricingRuleTypeDto,
    val credits: String? = null,
    val creditsPerUnit: String? = null,
    val rates: Map<String, ModelTokenRateDto> = emptyMap(),
    val effectiveFrom: OffsetDateTime,
)

data class ModelPriceUpsertRequest(
    val inputUsdPer1m: String,
    val outputUsdPer1m: String,
    val cacheReadUsdPer1m: String = "0",
    val cacheWriteUsdPer1m: String = "0",
    val effectiveFrom: OffsetDateTime,
)

data class ModelPriceResponse(
    val model: String,
    val inputUsdPer1m: String,
    val outputUsdPer1m: String,
    val cacheReadUsdPer1m: String,
    val cacheWriteUsdPer1m: String,
    val effectiveFrom: OffsetDateTime,
)

data class PlanUpsertRequest(
    val unitAmountMinor: Long,
    val unitCredits: String,
    val minorPerCredit: String? = null,
    val expiryPolicy: String = "NEVER",
    val expiryDays: Int? = null,
    val shortfallPolicy: String = "BLOCK",
    val arrearsLimit: String = "0",
    val settlementMethod: String = "NEXT_GRANT",
    val overageMinorPerCredit: String? = null,
)

data class PlanResponse(
    val code: String,
    val unitAmountMinor: Long,
    val unitCredits: String,
    val minorPerCredit: String?,
    val expiryPolicy: String,
    val expiryDays: Int?,
    val shortfallPolicy: String,
    val arrearsLimit: String,
    val settlementMethod: String,
    val overageMinorPerCredit: String?,
)

data class CustomerUpsertRequest(
    val planCode: String? = null,
    val shortfallPolicy: String? = null,
    val arrearsLimit: String? = null,
    val settlementMethod: String? = null,
)

data class CustomerResponse(
    val customerId: String,
    val planCode: String?,
    val shortfallPolicy: String?,
    val arrearsLimit: String?,
    val settlementMethod: String?,
)

data class UsageNodeDto(
    val node: String? = null,
    val model: String,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val costUsd: String? = null,
)

data class RateRequest(
    val feature: String,
    val quantity: Long? = null,
    val usage: List<UsageNodeDto> = emptyList(),
    val occurredAt: OffsetDateTime? = null,
)

data class RatedNodeResponse(
    val node: String?,
    val model: String,
    val credits: String,
    val costUsd: String,
    val costSource: String,
    val modelPriceVersion: OffsetDateTime?,
)

data class RateResponse(
    val feature: String,
    val rule: PricingRuleTypeDto,
    val credits: String,
    val priceVersion: OffsetDateTime,
    val costUsd: String,
    val unpricedCalls: Int,
    val nodes: List<RatedNodeResponse>,
)

data class UsageReportRequest(
    val customerId: String,
    val feature: String,
    val requestId: String? = null,
    val memberId: String? = null,
    val tags: Map<String, String> = emptyMap(),
    val quantity: Long? = null,
    val usage: List<UsageNodeDto> = emptyList(),
    val occurredAt: OffsetDateTime? = null,
)

data class UsageReportResponse(
    val usageEventId: UUID,
    val requestId: String?,
    val feature: String,
    val rule: PricingRuleTypeDto,
    val credits: String,
    val priceVersion: OffsetDateTime,
    val estRevenueMinor: Long,
    val costUsd: String,
    val unpricedCalls: Int,
    val nodes: List<RatedNodeResponse>,
)

data class LlmUsageItemRequest(
    val sourceEventId: String,
    val requestId: String? = null,
    val customerId: String? = null,
    val memberId: String? = null,
    val feature: String? = null,
    val node: String? = null,
    val tags: Map<String, String> = emptyMap(),
    val model: String,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val costUsd: String? = null,
    val occurredAt: OffsetDateTime? = null,
)

data class LlmUsageBatchRequest(
    val events: List<LlmUsageItemRequest>,
)

data class LlmUsageBatchResponse(
    val accepted: Int,
    val duplicates: Int,
    val totalCostUsd: String,
    val unpricedCalls: Int,
)

data class RevenueEventItemRequest(
    val sourceEventId: String,
    val requestId: String? = null,
    val customerId: String,
    val planCode: String? = null,
    val feature: String,
    val credits: String,
    val estRevenueMinor: Long,
    val occurredAt: OffsetDateTime,
)

data class RevenueEventBatchRequest(
    val events: List<RevenueEventItemRequest>,
)

data class RevenueEventBatchResponse(
    val accepted: Int,
    val duplicates: Int,
)

data class MarginRowResponse(
    val groupKey: String,
    val requests: Long,
    val llmCalls: Long,
    val credits: String,
    val estRevenueMinor: Long?,
    val costUsd: String,
    val unpricedCalls: Long,
    /**
     * LLM cost in tenant-currency minor units as a decimal string (fractions allowed, up to 6 places), converted at the
     * Display Exchange Rate in effect for each request; null if any priced call has no rate.
     */
    val costMinor: String? = null,
    /** estRevenueMinor - costMinor as a decimal string; null when either side is unknown. */
    val marginMinor: String? = null,
    /** Priced LLM calls with no Display Exchange Rate in effect when they occurred. */
    val unconvertedCalls: Long = 0,
)

data class MarginQueryResponse(
    val groupBy: String,
    val from: OffsetDateTime,
    val to: OffsetDateTime,
    val rows: List<MarginRowResponse>,
    /** Display Exchange Rates used for the range, oldest first. */
    val displayExchangeRates: List<DisplayExchangeRateResponse> = emptyList(),
)

/** Tenant-set USD -> tenant-currency rate, in minor units per 1 USD, used only to display margin. */
data class DisplayExchangeRateUpsertRequest(
    val minorPerUsd: String,
    val effectiveFrom: OffsetDateTime,
)

data class DisplayExchangeRateResponse(
    val minorPerUsd: String,
    val effectiveFrom: OffsetDateTime,
)
