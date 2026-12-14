package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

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
