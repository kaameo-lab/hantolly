package com.hantolly.model

enum class ErrorCode(
    val slug: String,
    val title: String,
) {
    INVALID_AMOUNT("invalid-amount", "Invalid Amount"),
    VALIDATION_ERROR("validation-error", "Validation Error"),
    UNAUTHORIZED("unauthorized", "Unauthorized"),
    INSUFFICIENT_BALANCE("insufficient-balance", "Insufficient Balance"),
    FORBIDDEN_SCOPE("forbidden-scope", "Forbidden Scope"),
    CUSTOMER_NOT_FOUND("customer-not-found", "Customer Not Found"),
    RESERVATION_NOT_FOUND("reservation-not-found", "Reservation Not Found"),
    FEATURE_PRICE_NOT_FOUND("feature-price-not-found", "Feature Price Not Found"),
    MODEL_RATE_NOT_FOUND("model-rate-not-found", "Model Rate Not Found"),
    INVALID_PRICING_RULE("invalid-pricing-rule", "Invalid Pricing Rule"),
    MISSING_IDEMPOTENCY_KEY("missing-idempotency-key", "Missing Idempotency Key"),
    INVALID_MARGIN_QUERY("invalid-margin-query", "Invalid Margin Query"),
    IDEMPOTENCY_CONFLICT("idempotency-conflict", "Idempotency Conflict"),
    RESERVATION_EXPIRED("reservation-expired", "Reservation Expired"),
    RESERVATION_ALREADY_FINALIZED("reservation-already-finalized", "Reservation Already Finalized"),
    REFUND_EXCEEDS_PAID("refund-exceeds-paid", "Refund Exceeds Paid Amount"),
    NOT_FOUND("not-found", "Not Found"),
    METHOD_NOT_ALLOWED("method-not-allowed", "Method Not Allowed"),
    NOT_ACCEPTABLE("not-acceptable", "Not Acceptable"),
    UNSUPPORTED_MEDIA_TYPE("unsupported-media-type", "Unsupported Media Type"),
    INTERNAL_ERROR("internal-error", "Internal Server Error"),
    ;

    fun problemTypeUri(): String = "$PROBLEM_TYPE_BASE/$slug"

    companion object {
        const val PROBLEM_TYPE_BASE: String = "https://hantolly.com/errors"

        /** Fallback code for errors raised by the web framework itself rather than by Hantolly code. */
        fun forStatus(status: Int): ErrorCode =
            when (status) {
                401 -> UNAUTHORIZED
                404 -> NOT_FOUND
                405 -> METHOD_NOT_ALLOWED
                406 -> NOT_ACCEPTABLE
                415 -> UNSUPPORTED_MEDIA_TYPE
                in 500..599 -> INTERNAL_ERROR
                else -> VALIDATION_ERROR
            }
    }
}

/**
 * RFC 9457 Problem Details payload with top-level machine-readable extension members
 * (`code`, `details`, `requestId`). Framework-free DTO for SDKs and OpenAPI schemas.
 */
data class ProblemDetailResponse(
    val type: String,
    val title: String,
    val status: Int,
    val detail: String,
    val instance: String? = null,
    val code: ErrorCode,
    val details: Map<String, Any?> = emptyMap(),
    val requestId: String? = null,
)
