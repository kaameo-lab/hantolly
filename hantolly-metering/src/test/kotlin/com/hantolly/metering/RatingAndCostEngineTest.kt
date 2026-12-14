package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RatingAndCostEngineTest {
    private val effectiveFrom: Instant = Instant.parse("2027-01-01T00:00:00Z")

    @Test
    fun `MODEL_TOKEN_RATES matches exact multi-node LangGraph calculation and reconciles sum`() {
        val rule =
            PricingRuleVersion(
                feature = "report.generate",
                ruleType = PricingRuleType.MODEL_TOKEN_RATES,
                creditsOrUnitPrice = LedgerAmount.ZERO,
                tokenRates =
                    mapOf(
                        "small-model" to
                            TokenCreditRate(
                                inputMicrosPer1m = 100_000_000L, // 0.0001 credits/token
                                outputMicrosPer1m = 500_000_000L, // 0.0005 credits/token
                            ),
                        "large-model" to
                            TokenCreditRate(
                                inputMicrosPer1m = 500_000_000L, // 0.0005 credits/token
                                outputMicrosPer1m = 4_000_000_000L, // 0.004 credits/token
                            ),
                    ),
                effectiveFrom = effectiveFrom,
            )

        val nodes =
            listOf(
                UsageNodeInput(node = "planner", model = "small-model", inputTokens = 1_200, outputTokens = 300),
                UsageNodeInput(node = "writer", model = "large-model", inputTokens = 8_000, outputTokens = 3_500),
                UsageNodeInput(node = "reviewer", model = "small-model", inputTokens = 4_000, outputTokens = 200),
            )

        val result = RatingEngine.rate(rule, quantity = null, nodes = nodes)

        // planner: 0.12 + 0.15 = 0.27; writer: 4.00 + 14.00 = 18.00; reviewer: 0.40 + 0.10 = 0.50 => 18.77
        assertEquals(LedgerAmount(270_000L), result.nodeCredits[0])
        assertEquals(LedgerAmount(18_000_000L), result.nodeCredits[1])
        assertEquals(LedgerAmount(500_000L), result.nodeCredits[2])
        assertEquals(LedgerAmount(18_770_000L), result.totalCredits)
        assertEquals(result.totalCredits.micros, result.nodeCredits.sumOf { it.micros })
    }

    @Test
    fun `MODEL_TOKEN_RATES applies per-node floor for sub-micro cached token rates`() {
        val rule =
            PricingRuleVersion(
                feature = "cheap.chat",
                ruleType = PricingRuleType.MODEL_TOKEN_RATES,
                creditsOrUnitPrice = LedgerAmount.ZERO,
                tokenRates =
                    mapOf(
                        "mini-model" to
                            TokenCreditRate(
                                inputMicrosPer1m = 100_000L, // 0.0000001 credits/token (0.1 micro/token)
                                outputMicrosPer1m = 400_000L,
                                cacheReadMicrosPer1m = 25_000L, // 0.025 micro/token
                            ),
                    ),
                effectiveFrom = effectiveFrom,
            )

        // 7 * 100_000 + 3 * 25_000 = 775_000 / 1_000_000 = 0 (floor)
        // 15 * 100_000 = 1_500_000 / 1_000_000 = 1 (floor)
        val result =
            RatingEngine.rate(
                rule,
                quantity = null,
                nodes =
                    listOf(
                        UsageNodeInput(node = "a", model = "mini-model", inputTokens = 7, cacheReadTokens = 3),
                        UsageNodeInput(node = "b", model = "mini-model", inputTokens = 15),
                    ),
            )

        assertEquals(listOf(LedgerAmount(0L), LedgerAmount(1L)), result.nodeCredits)
        assertEquals(LedgerAmount(1L), result.totalCredits)
    }

    @Test
    fun `FIXED_PER_REQUEST and QUANTITY_X_UNIT compute exact totals and zero node credits`() {
        val fixed =
            PricingRuleVersion(
                feature = "doc.summary",
                ruleType = PricingRuleType.FIXED_PER_REQUEST,
                creditsOrUnitPrice = LedgerAmount(10_000_000L),
                effectiveFrom = effectiveFrom,
            )
        val fixedRes =
            RatingEngine.rate(
                fixed,
                quantity = null,
                nodes = listOf(UsageNodeInput(node = "summarize", model = "small-model", inputTokens = 500, outputTokens = 100)),
            )
        assertEquals(LedgerAmount(10_000_000L), fixedRes.totalCredits)
        assertEquals(listOf(LedgerAmount.ZERO), fixedRes.nodeCredits)

        val qtyRule =
            PricingRuleVersion(
                feature = "image.generate",
                ruleType = PricingRuleType.QUANTITY_X_UNIT,
                creditsOrUnitPrice = LedgerAmount(50_000_000L),
                effectiveFrom = effectiveFrom,
            )
        val qtyRes = RatingEngine.rate(qtyRule, quantity = 3L, nodes = emptyList())
        assertEquals(LedgerAmount(150_000_000L), qtyRes.totalCredits)

        assertFailsWith<InvalidPricingRuleException> {
            RatingEngine.rate(qtyRule, quantity = null, nodes = emptyList())
        }
    }

    @Test
    fun `MODEL_TOKEN_RATES fails when an unconfigured model appears in usage`() {
        val rule =
            PricingRuleVersion(
                feature = "report.generate",
                ruleType = PricingRuleType.MODEL_TOKEN_RATES,
                creditsOrUnitPrice = LedgerAmount.ZERO,
                tokenRates = mapOf("small-model" to TokenCreditRate(100_000_000L, 500_000_000L)),
                effectiveFrom = effectiveFrom,
            )
        assertFailsWith<ModelRateNotFoundException> {
            RatingEngine.rate(
                rule,
                quantity = null,
                nodes = listOf(UsageNodeInput(model = "unknown-model", inputTokens = 100, outputTokens = 50)),
            )
        }
    }

    @Test
    fun `CostCalculator applies 3-tier resolution REPORTED then COMPUTED then UNPRICED`() {
        val price =
            ModelPriceVersion(
                model = "large-model",
                inputUsdPer1m = UsdMicros(3_000_000L), // $3 / 1M
                outputUsdPer1m = UsdMicros(15_000_000L), // $15 / 1M
                cacheReadUsdPer1m = UsdMicros(300_000L), // $0.30 / 1M
                cacheWriteUsdPer1m = UsdMicros(3_750_000L), // $3.75 / 1M
                effectiveFrom = effectiveFrom,
            )

        // 1. REPORTED takes precedence over catalog
        val reported =
            CostCalculator.calculate(
                UsageNodeInput(model = "large-model", inputTokens = 8_000, outputTokens = 3_500, reportedCostUsd = UsdMicros(99_999L)),
                catalogPrice = price,
            )
        assertEquals(CostSource.REPORTED, reported.costSource)
        assertEquals(UsdMicros(99_999L), reported.costUsd)
        assertEquals(null, reported.modelPriceEffectiveFrom)

        // 2. COMPUTED from catalog: 8,000 * $3/1M ($0.024 = 24,000) + 3,500 * $15/1M ($0.0525 = 52,500) = 76,500 micro-USD
        val computed =
            CostCalculator.calculate(
                UsageNodeInput(model = "large-model", inputTokens = 8_000, outputTokens = 3_500),
                catalogPrice = price,
            )
        assertEquals(CostSource.COMPUTED, computed.costSource)
        assertEquals(UsdMicros(76_500L), computed.costUsd)
        assertEquals(effectiveFrom, computed.modelPriceEffectiveFrom)

        // 3. UNPRICED when neither reported cost nor catalog exists
        val unpriced =
            CostCalculator.calculate(
                UsageNodeInput(model = "brand-new-model", inputTokens = 1_000, outputTokens = 200),
                catalogPrice = null,
            )
        assertEquals(CostSource.UNPRICED, unpriced.costSource)
        assertEquals(UsdMicros.ZERO, unpriced.costUsd)
        assertEquals(null, unpriced.modelPriceEffectiveFrom)
    }

    @Test
    fun `estimateRevenueMinor uses explicit minorPerCredit or plan average with floor`() {
        val planAvg =
            PlanConfig(
                code = "personal",
                unitAmountMinor = 9_900L,
                unitCredits = LedgerAmount(1_000L * LedgerAmount.SCALE), // 1,000 credits for 9,900 KRW -> 9.9 KRW/credit
            )
        // 18.77 credits * 9.9 = 185.823 -> floor = 185
        assertEquals(185L, RatingEngine.estimateRevenueMinor(LedgerAmount(18_770_000L), planAvg))

        val planExplicit = planAvg.copy(minorPerCredit = BigDecimal("12.000000"))
        // 18.77 * 12 = 225.24 -> floor = 225
        assertEquals(225L, RatingEngine.estimateRevenueMinor(LedgerAmount(18_770_000L), planExplicit))
        assertEquals(0L, RatingEngine.estimateRevenueMinor(LedgerAmount(18_770_000L), null))
    }
}
