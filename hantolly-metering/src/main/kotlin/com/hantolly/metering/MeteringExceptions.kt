package com.hantolly.metering

open class MeteringException(
    message: String,
) : RuntimeException(message)

class InvalidPricingRuleException(
    message: String,
) : MeteringException(message)

class ModelRateNotFoundException(
    val feature: String,
    val model: String,
) : MeteringException("No token credit rate configured for model '$model' on feature '$feature'")

class InvalidMarginQueryException(
    message: String,
) : MeteringException(message)
