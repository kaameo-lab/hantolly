package com.hantolly.metering

open class MeteringException(
    message: String,
) : RuntimeException(message)

class PriceNotFoundException(
    val feature: String,
) : MeteringException("No effective price configured for feature '$feature'")

class IdempotencyConflictException(
    val key: String,
) : MeteringException("Idempotency key '$key' was already used with a different request")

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
