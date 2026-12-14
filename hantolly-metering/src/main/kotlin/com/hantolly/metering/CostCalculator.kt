package com.hantolly.metering

import java.math.BigInteger
import java.time.Instant

data class NodeCostResult(
    val costUsd: UsdMicros,
    val costSource: CostSource,
    val modelPriceEffectiveFrom: Instant?,
)

/**
 * Pure 3-tier deterministic LLM USD micro-cost calculator:
 * 1) Caller-provided cost -> [CostSource.REPORTED]
 * 2) Tenant-configured [ModelPriceVersion] -> [CostSource.COMPUTED] (exact BigInteger FLOOR)
 * 3) Neither available -> [CostSource.UNPRICED] (0 micro-USD, never blocks credit rating)
 */
object CostCalculator {
    private val ONE_MILLION: BigInteger = BigInteger.valueOf(1_000_000L)

    fun calculate(
        inputTokens: Long,
        outputTokens: Long,
        cacheReadTokens: Long,
        cacheWriteTokens: Long,
        reportedCostUsd: UsdMicros?,
        catalogPrice: ModelPriceVersion?,
    ): NodeCostResult {
        if (reportedCostUsd != null) {
            return NodeCostResult(
                costUsd = reportedCostUsd,
                costSource = CostSource.REPORTED,
                modelPriceEffectiveFrom = null,
            )
        }
        if (catalogPrice == null) {
            return NodeCostResult(
                costUsd = UsdMicros.ZERO,
                costSource = CostSource.UNPRICED,
                modelPriceEffectiveFrom = null,
            )
        }
        val numerator =
            BigInteger
                .valueOf(inputTokens)
                .multiply(BigInteger.valueOf(catalogPrice.inputUsdPer1m.micros))
                .add(BigInteger.valueOf(outputTokens).multiply(BigInteger.valueOf(catalogPrice.outputUsdPer1m.micros)))
                .add(BigInteger.valueOf(cacheReadTokens).multiply(BigInteger.valueOf(catalogPrice.cacheReadUsdPer1m.micros)))
                .add(BigInteger.valueOf(cacheWriteTokens).multiply(BigInteger.valueOf(catalogPrice.cacheWriteUsdPer1m.micros)))
        return NodeCostResult(
            costUsd = UsdMicros(numerator.divide(ONE_MILLION).longValueExact()),
            costSource = CostSource.COMPUTED,
            modelPriceEffectiveFrom = catalogPrice.effectiveFrom,
        )
    }

    fun calculate(
        node: UsageNodeInput,
        catalogPrice: ModelPriceVersion?,
    ): NodeCostResult =
        calculate(
            inputTokens = node.inputTokens,
            outputTokens = node.outputTokens,
            cacheReadTokens = node.cacheReadTokens,
            cacheWriteTokens = node.cacheWriteTokens,
            reportedCostUsd = node.reportedCostUsd,
            catalogPrice = catalogPrice,
        )
}
