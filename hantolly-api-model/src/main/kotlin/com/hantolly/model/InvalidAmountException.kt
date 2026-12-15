package com.hantolly.model

/**
 * A wire amount (credits, USD, per-token rate, display exchange rate) that does not parse or is out of range.
 *
 * Extends [IllegalArgumentException] so callers that catch that keep working; the server maps this type,
 * not the message text, to [ErrorCode.INVALID_AMOUNT].
 */
class InvalidAmountException(
    message: String,
) : IllegalArgumentException(message)
