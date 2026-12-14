package com.hantolly.metering

import java.time.Instant

enum class CostSource {
    REPORTED,
    COMPUTED,
    UNPRICED,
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
