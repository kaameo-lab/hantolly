package com.hantolly.model

/**
 * Exact 1/1,000,000-USD (micro-dollar) amount encoded as a decimal string on the wire
 * (e.g. "3", "0.15", "0.00018"). Never uses floating-point arithmetic.
 */
@JvmInline
value class UsdMicroAmount(
    val micros: Long,
) : Comparable<UsdMicroAmount> {
    init {
        require(micros >= 0) { "UsdMicroAmount must be non-negative: $micros" }
    }

    override fun compareTo(other: UsdMicroAmount): Int = micros.compareTo(other.micros)

    fun toDecimalString(): String {
        val whole = micros / SCALE
        val frac = micros % SCALE
        if (frac == 0L) return whole.toString()
        val padded = frac.toString().padStart(FRACTION_DIGITS, '0').trimEnd('0')
        return "$whole.$padded"
    }

    companion object {
        const val SCALE: Long = 1_000_000L
        private const val FRACTION_DIGITS: Int = 6
        val ZERO: UsdMicroAmount = UsdMicroAmount(0L)
        private val VALID_PATTERN = Regex("^(0|[1-9][0-9]{0,11})(\\.[0-9]{1,6})?$")

        fun parse(raw: String): UsdMicroAmount {
            if (!VALID_PATTERN.matches(raw)) {
                throw InvalidAmountException(
                    "Invalid USD amount format: '$raw'. Expected non-negative decimal with up to $FRACTION_DIGITS fractional digits.",
                )
            }
            val dotIdx = raw.indexOf('.')
            if (dotIdx < 0) {
                val whole = raw.toLong()
                return UsdMicroAmount(Math.multiplyExact(whole, SCALE))
            }
            val whole = raw.substring(0, dotIdx).toLong()
            val fracPart = raw.substring(dotIdx + 1).padEnd(FRACTION_DIGITS, '0').toLong()
            return UsdMicroAmount(Math.addExact(Math.multiplyExact(whole, SCALE), fracPart))
        }
    }
}
