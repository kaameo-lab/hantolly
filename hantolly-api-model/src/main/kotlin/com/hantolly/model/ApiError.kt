package com.hantolly.model

enum class ErrorCode {
    INVALID_AMOUNT,
    VALIDATION_ERROR,
    UNAUTHORIZED,
    INSUFFICIENT_BALANCE,
    FORBIDDEN_SCOPE,
    CUSTOMER_NOT_FOUND,
    RESERVATION_NOT_FOUND,
    FEATURE_PRICE_NOT_FOUND,
    MODEL_RATE_NOT_FOUND,
    INVALID_PRICING_RULE,
    MISSING_IDEMPOTENCY_KEY,
    INVALID_MARGIN_QUERY,
    IDEMPOTENCY_CONFLICT,
    RESERVATION_EXPIRED,
    RESERVATION_ALREADY_FINALIZED,
    REFUND_EXCEEDS_PAID,
    EXCEEDS_RESERVED_QUANTITY,
}

data class ErrorResponse(
    val code: ErrorCode,
    val message: String,
    val details: Map<String, Any?> = emptyMap(),
    val requestId: String? = null,
)
