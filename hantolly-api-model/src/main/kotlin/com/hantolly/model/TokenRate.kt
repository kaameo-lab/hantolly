package com.hantolly.model

/**
 * Exact credit rate per token stored as micro-credits per 1,000,000 tokens (1/10^12 credits per token).
 *
 * Accepts per-token decimal strings with up to 12 fractional digits (e.g. "0.0001", "0.0000001")
 * so even sub-micro cached token prices are represented with exact integer math.
 */
@JvmInline
value class TokenRate(
    val microsPer1mTokens: Long,
) : Comparable<TokenRate> {
    init {
        require(microsPer1mTokens >= 0) { "TokenRate must be non-negative: $microsPer1mTokens" }
    }

    override fun compareTo(other: TokenRate): Int = microsPer1mTokens.compareTo(other.microsPer1mTokens)

    fun toPerTokenDecimalString(): String {
        val whole = microsPer1mTokens / PER_TOKEN_SCALE
        val frac = microsPer1mTokens % PER_TOKEN_SCALE
        if (frac == 0L) return whole.toString()
        val padded = frac.toString().padStart(FRACTION_DIGITS, '0').trimEnd('0')
        return "$whole.$padded"
    }

    companion object {
        const val PER_TOKEN_SCALE: Long = 1_000_000_000_000L
        private const val FRACTION_DIGITS: Int = 12
        val ZERO: TokenRate = TokenRate(0L)
        private val VALID_PATTERN = Regex("^(0|[1-9][0-9]{0,5})(\\.[0-9]{1,12})?$")

        fun parsePerToken(raw: String): TokenRate {
            if (!VALID_PATTERN.matches(raw)) {
                throw InvalidAmountException(
                    "Invalid per-token rate format: '$raw'. Expected non-negative decimal with up to $FRACTION_DIGITS fractional digits.",
                )
            }
            val dotIdx = raw.indexOf('.')
            if (dotIdx < 0) {
                val whole = raw.toLong()
                return TokenRate(Math.multiplyExact(whole, PER_TOKEN_SCALE))
            }
            val whole = raw.substring(0, dotIdx).toLong()
            val fracPart = raw.substring(dotIdx + 1).padEnd(FRACTION_DIGITS, '0').toLong()
            return TokenRate(Math.addExact(Math.multiplyExact(whole, PER_TOKEN_SCALE), fracPart))
        }
    }
}
