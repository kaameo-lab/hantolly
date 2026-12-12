package com.hantolly.metering

import com.hantolly.ledger.LedgerAmount
import java.math.BigDecimal
import java.math.BigInteger
import java.math.RoundingMode

data class RatingComputation(
    val totalCredits: LedgerAmount,
    val nodeCredits: List<LedgerAmount>,
)

/**
 * Pure deterministic credit rating engine supporting all three Phase 1 pricing rules
 * using exact integer/BigInteger arithmetic (zero floating-point).
 *
 * For [PricingRuleType.MODEL_TOKEN_RATES], each node is floored to micro-credits and
 * [RatingComputation.totalCredits] is the exact sum of node credits so per-node breakdowns
 * always reconcile 100% with request totals.
 */
object RatingEngine {
    private val ONE_MILLION: BigInteger = BigInteger.valueOf(1_000_000L)
    private val CREDIT_SCALE_DECIMAL: BigDecimal = BigDecimal.valueOf(LedgerAmount.SCALE)

    fun rate(
        rule: PricingRuleVersion,
        quantity: Long?,
        nodes: List<UsageNodeInput>,
    ): RatingComputation =
        when (rule.ruleType) {
            PricingRuleType.FIXED_PER_REQUEST -> {
                RatingComputation(
                    totalCredits = rule.creditsOrUnitPrice,
                    nodeCredits = List(nodes.size) { LedgerAmount.ZERO },
                )
            }

            PricingRuleType.QUANTITY_X_UNIT -> {
                val qty =
                    quantity
                        ?: throw InvalidPricingRuleException(
                            "Feature '${rule.feature}' uses QUANTITY_X_UNIT and requires a non-negative quantity",
                        )
                if (qty < 0) {
                    throw InvalidPricingRuleException("quantity must be non-negative: $qty")
                }
                RatingComputation(
                    totalCredits = rule.creditsOrUnitPrice * qty,
                    nodeCredits = List(nodes.size) { LedgerAmount.ZERO },
                )
            }

            PricingRuleType.MODEL_TOKEN_RATES -> {
                if (nodes.isEmpty()) {
                    throw InvalidPricingRuleException(
                        "Feature '${rule.feature}' uses MODEL_TOKEN_RATES and requires at least one usage node",
                    )
                }
                var sumMicros = 0L
                val perNode =
                    nodes.map { node ->
                        val rate =
                            rule.tokenRates[node.model]
                                ?: throw ModelRateNotFoundException(rule.feature, node.model)
                        val nodeMicros = computeNodeMicros(node, rate)
                        sumMicros = Math.addExact(sumMicros, nodeMicros)
                        LedgerAmount(nodeMicros)
                    }
                RatingComputation(
                    totalCredits = LedgerAmount(sumMicros),
                    nodeCredits = perNode,
                )
            }
        }

    fun estimateRevenueMinor(
        ratedCredits: LedgerAmount,
        plan: PlanConfig?,
    ): Long {
        if (plan == null || ratedCredits.micros == 0L) return 0L
        val explicit = plan.minorPerCredit
        if (explicit != null) {
            return BigDecimal
                .valueOf(ratedCredits.micros)
                .multiply(explicit)
                .divide(CREDIT_SCALE_DECIMAL, 0, RoundingMode.FLOOR)
                .longValueExact()
        }
        return BigInteger
            .valueOf(ratedCredits.micros)
            .multiply(BigInteger.valueOf(plan.unitAmountMinor))
            .divide(BigInteger.valueOf(plan.unitCredits.micros))
            .longValueExact()
    }

    private fun computeNodeMicros(
        node: UsageNodeInput,
        rate: TokenCreditRate,
    ): Long {
        val numerator =
            BigInteger
                .valueOf(node.inputTokens)
                .multiply(BigInteger.valueOf(rate.inputMicrosPer1m))
                .add(BigInteger.valueOf(node.outputTokens).multiply(BigInteger.valueOf(rate.outputMicrosPer1m)))
                .add(BigInteger.valueOf(node.cacheReadTokens).multiply(BigInteger.valueOf(rate.cacheReadMicrosPer1m)))
                .add(BigInteger.valueOf(node.cacheWriteTokens).multiply(BigInteger.valueOf(rate.cacheWriteMicrosPer1m)))
        return numerator.divide(ONE_MILLION).longValueExact()
    }
}
