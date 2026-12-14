package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import java.time.Instant
import java.util.UUID

data class UsageNodeInput(
    val node: String? = null,
    val model: String,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
    val cacheReadTokens: Long = 0L,
    val cacheWriteTokens: Long = 0L,
    val reportedCostUsd: UsdMicros? = null,
) {
    init {
        require(model.isNotBlank()) { "model must not be blank" }
        require(inputTokens >= 0) { "inputTokens must be non-negative" }
        require(outputTokens >= 0) { "outputTokens must be non-negative" }
        require(cacheReadTokens >= 0) { "cacheReadTokens must be non-negative" }
        require(cacheWriteTokens >= 0) { "cacheWriteTokens must be non-negative" }
    }
}

data class RatedNode(
    val node: String?,
    val model: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val cacheReadTokens: Long,
    val cacheWriteTokens: Long,
    val ratedCredits: LedgerAmount,
    val costUsd: UsdMicros,
    val costSource: CostSource,
    val modelPriceEffectiveFrom: Instant?,
)

data class RateCommand(
    val tenantId: UUID,
    val feature: String,
    val quantity: Long? = null,
    val usage: List<UsageNodeInput> = emptyList(),
    val occurredAt: Instant? = null,
)

data class RateResult(
    val feature: String,
    val ruleType: PricingRuleType,
    val ratedCredits: LedgerAmount,
    val priceEffectiveFrom: Instant,
    val totalCostUsd: UsdMicros,
    val unpricedCalls: Int,
    val nodes: List<RatedNode>,
)

data class RecordUsageCommand(
    val tenantId: UUID,
    val idempotencyKey: String,
    val customerId: String,
    val feature: String,
    val requestId: String? = null,
    val memberId: String? = null,
    val tags: Map<String, String> = emptyMap(),
    val quantity: Long? = null,
    val usage: List<UsageNodeInput> = emptyList(),
    val occurredAt: Instant? = null,
) {
    init {
        require(idempotencyKey.isNotBlank()) { "idempotencyKey must not be blank" }
        require(customerId.isNotBlank()) { "customerId must not be blank" }
        require(feature.isNotBlank()) { "feature must not be blank" }
        require(quantity == null || quantity >= 0) { "quantity must be non-negative" }
    }
}

data class RecordUsageResult(
    val usageEventId: UUID,
    val requestId: String?,
    val feature: String,
    val ruleType: PricingRuleType,
    val ratedCredits: LedgerAmount,
    val priceEffectiveFrom: Instant,
    val estRevenueMinor: Long,
    val totalCostUsd: UsdMicros,
    val unpricedCalls: Int,
    val nodes: List<RatedNode>,
    val replayed: Boolean = false,
)

data class LlmUsageEventInput(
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
    val reportedCostUsd: UsdMicros? = null,
    val occurredAt: Instant? = null,
) {
    init {
        require(sourceEventId.isNotBlank()) { "sourceEventId must not be blank" }
        require(model.isNotBlank()) { "model must not be blank" }
        require(inputTokens >= 0) { "inputTokens must be non-negative" }
        require(outputTokens >= 0) { "outputTokens must be non-negative" }
        require(cacheReadTokens >= 0) { "cacheReadTokens must be non-negative" }
        require(cacheWriteTokens >= 0) { "cacheWriteTokens must be non-negative" }
    }
}

data class LlmUsageBatchResult(
    val accepted: Int,
    val duplicates: Int,
    val totalCostUsd: UsdMicros,
    val unpricedCalls: Int,
)

data class RevenueEventInput(
    val sourceEventId: String,
    val requestId: String? = null,
    val customerId: String,
    val planCode: String? = null,
    val feature: String,
    val credits: LedgerAmount,
    val estRevenueMinor: Long,
    val occurredAt: Instant,
) {
    init {
        require(sourceEventId.isNotBlank()) { "sourceEventId must not be blank" }
        require(customerId.isNotBlank()) { "customerId must not be blank" }
        require(feature.isNotBlank()) { "feature must not be blank" }
        require(credits.micros >= 0) { "credits must be non-negative" }
        require(estRevenueMinor >= 0) { "estRevenueMinor must be non-negative" }
    }
}

data class RevenueEventBatchResult(
    val accepted: Int,
    val duplicates: Int,
)
