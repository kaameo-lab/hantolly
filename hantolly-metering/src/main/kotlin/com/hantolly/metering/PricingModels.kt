package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import java.time.Instant

enum class PricingRuleType {
    FIXED_PER_REQUEST,
    QUANTITY_X_UNIT,
    MODEL_TOKEN_RATES,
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
