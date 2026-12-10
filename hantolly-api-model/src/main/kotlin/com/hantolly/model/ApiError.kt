// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: Apache-2.0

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
