package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import java.math.BigDecimal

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
