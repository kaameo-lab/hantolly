// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: Apache-2.0

package com.hantolly.model

/**
 * Exact 1/1000-unit credit amount encoded as a decimal string on the wire (e.g. "10", "0.125").
 * Never uses floating-point arithmetic.
 */
@JvmInline
value class CreditAmount(val micros: Long) : Comparable<CreditAmount> {
    init {
        require(micros >= 0) { "CreditAmount must be non-negative: $micros" }
    }

    override fun compareTo(other: CreditAmount): Int = micros.compareTo(other.micros)

    fun toDecimalString(): String {
        val whole = micros / SCALE
        val frac = micros % SCALE
        if (frac == 0L) return whole.toString()
        val padded = frac.toString().padStart(3, '0').trimEnd('0')
        return "$whole.$padded"
    }

    companion object {
        const val SCALE: Long = 1_000L
        val ZERO: CreditAmount = CreditAmount(0L)
        private val VALID_PATTERN = Regex("^(0|[1-9][0-9]{0,11})(\\.[0-9]{1,3})?$")

        fun parse(raw: String): CreditAmount {
            require(VALID_PATTERN.matches(raw)) {
                "Invalid credit amount format: '$raw'. Expected non-negative decimal with up to 3 fractional digits."
            }
            val dotIdx = raw.indexOf('.')
            if (dotIdx < 0) {
                val whole = raw.toLong()
                return CreditAmount(Math.multiplyExact(whole, SCALE))
            }
            val whole = raw.substring(0, dotIdx).toLong()
            val fracPart = raw.substring(dotIdx + 1).padEnd(3, '0').toLong()
            return CreditAmount(Math.addExact(Math.multiplyExact(whole, SCALE), fracPart))
        }
    }
}
