package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

enum class PricingRuleType {
    FIXED_PER_REQUEST,
    QUANTITY_X_UNIT,
    MODEL_TOKEN_RATES,
}

enum class CostSource {
    REPORTED,
    COMPUTED,
    UNPRICED,
}

data class TokenCreditRate(
    val inputMicrosPer1m: Long,
    val outputMicrosPer1m: Long,
    val cacheReadMicrosPer1m: Long = 0L,
    val cacheWriteMicrosPer1m: Long = 0L,
) {
    init {
        require(inputMicrosPer1m >= 0) { "inputMicrosPer1m must be non-negative" }
        require(outputMicrosPer1m >= 0) { "outputMicrosPer1m must be non-negative" }
        require(cacheReadMicrosPer1m >= 0) { "cacheReadMicrosPer1m must be non-negative" }
        require(cacheWriteMicrosPer1m >= 0) { "cacheWriteMicrosPer1m must be non-negative" }
    }
}

data class PricingRuleVersion(
    val feature: String,
    val ruleType: PricingRuleType,
    val creditsOrUnitPrice: LedgerAmount,
    val tokenRates: Map<String, TokenCreditRate> = emptyMap(),
    val effectiveFrom: Instant,
) {
    init {
        require(feature.isNotBlank()) { "feature must not be blank" }
        require(creditsOrUnitPrice.micros >= 0) { "creditsOrUnitPrice must be non-negative" }
        if (ruleType == PricingRuleType.MODEL_TOKEN_RATES) {
            if (tokenRates.isEmpty()) {
                throw InvalidPricingRuleException("MODEL_TOKEN_RATES requires at least one model rate")
            }
        }
    }
}

data class ModelPriceVersion(
    val model: String,
    val inputUsdPer1m: UsdMicros,
    val outputUsdPer1m: UsdMicros,
    val cacheReadUsdPer1m: UsdMicros = UsdMicros.ZERO,
    val cacheWriteUsdPer1m: UsdMicros = UsdMicros.ZERO,
    val effectiveFrom: Instant,
) {
    init {
        require(model.isNotBlank()) { "model must not be blank" }
    }
}

data class PlanConfig(
    val code: String,
    val unitAmountMinor: Long,
    val unitCredits: LedgerAmount,
    val minorPerCredit: BigDecimal? = null,
    val expiryPolicy: String = "NEVER",
    val expiryDays: Int? = null,
    val shortfallPolicy: String = "BLOCK",
    val arrearsLimit: LedgerAmount = LedgerAmount.ZERO,
    val settlementMethod: String = "NEXT_GRANT",
    val overageMinorPerCredit: BigDecimal? = null,
) {
    init {
        require(code.isNotBlank()) { "plan code must not be blank" }
        require(unitAmountMinor >= 0) { "unitAmountMinor must be non-negative" }
        require(unitCredits.micros > 0) { "unitCredits must be positive" }
        require(minorPerCredit == null || minorPerCredit >= BigDecimal.ZERO) { "minorPerCredit must be non-negative" }
        require(arrearsLimit.micros >= 0) { "arrearsLimit must be non-negative" }
    }
}

data class CustomerConfig(
    val customerId: String,
    val planCode: String? = null,
    val shortfallPolicy: String? = null,
    val arrearsLimit: LedgerAmount? = null,
    val settlementMethod: String? = null,
) {
    init {
        require(customerId.isNotBlank()) { "customerId must not be blank" }
        require(arrearsLimit == null || arrearsLimit.micros >= 0) { "arrearsLimit must be non-negative" }
    }
}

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

sealed interface MarginGroupBy {
    val label: String

    data object Feature : MarginGroupBy {
        override val label: String = "feature"
    }

    data object Customer : MarginGroupBy {
        override val label: String = "customer"
    }

    data object Plan : MarginGroupBy {
        override val label: String = "plan"
    }

    data object Node : MarginGroupBy {
        override val label: String = "node"
    }

    data class Tag(
        val key: String,
    ) : MarginGroupBy {
        override val label: String = "tag:$key"

        init {
            if (!TAG_KEY_PATTERN.matches(key)) {
                throw InvalidMarginQueryException("Invalid tag key: '$key'")
            }
        }
    }

    companion object {
        private val TAG_KEY_PATTERN = Regex("^[a-zA-Z0-9_.-]{1,64}$")

        fun parse(raw: String): MarginGroupBy =
            when {
                raw == "feature" -> Feature

                raw == "customer" -> Customer

                raw == "plan" -> Plan

                raw == "node" -> Node

                raw.startsWith("tag:") -> Tag(raw.removePrefix("tag:"))

                else -> throw InvalidMarginQueryException(
                    "Unsupported group parameter: '$raw'. Expected feature, customer, plan, node, or tag:<key>.",
                )
            }
    }
}

data class MarginQuery(
    val tenantId: UUID,
    val from: Instant,
    val to: Instant,
    val groupBy: MarginGroupBy,
    val feature: String? = null,
    val customerId: String? = null,
    val memberId: String? = null,
) {
    init {
        if (!to.isAfter(from)) {
            throw InvalidMarginQueryException("'to' ($to) must be after 'from' ($from)")
        }
    }
}

/**
 * Tenant-set USD -> tenant-currency rate (minor units per 1 USD) used only to display margin (ADR-0007).
 */
data class DisplayExchangeRate(
    val effectiveFrom: Instant,
    val minorPerUsd: BigDecimal,
) {
    init {
        require(minorPerUsd > BigDecimal.ZERO) { "Invalid display exchange rate $minorPerUsd: must be positive" }
    }
}

data class MarginRow(
    val groupKey: String,
    val requests: Long,
    val llmCalls: Long,
    val ratedCredits: LedgerAmount,
    val estRevenueMinor: Long?,
    val costUsd: UsdMicros,
    val unpricedCalls: Long,
    /**
     * LLM cost in tenant-currency minor units (fractions allowed) at each request's Display Exchange Rate,
     * summed exactly and rounded once to 6 decimals; null if any priced call lacks a rate.
     */
    val costMinor: BigDecimal? = null,
    /** Priced LLM calls with no Display Exchange Rate in effect when they occurred. */
    val unconvertedCalls: Long = 0L,
) {
    val marginMinor: BigDecimal?
        get() = if (estRevenueMinor != null && costMinor != null) BigDecimal.valueOf(estRevenueMinor) - costMinor else null
}

data class MarginReport(
    val rows: List<MarginRow>,
    val displayExchangeRates: List<DisplayExchangeRate>,
)
