package com.hantolly.core

/**
 * Unit-agnostic quantity scaled by 1,000,000 (1/1,000,000 unit, micros), shared by metering and the ledger.
 * Keeps both modules reusable across credits, budgets, or currency units.
 */
@JvmInline
value class LedgerAmount(
    val micros: Long,
) : Comparable<LedgerAmount> {
    operator fun plus(other: LedgerAmount): LedgerAmount = LedgerAmount(Math.addExact(micros, other.micros))

    operator fun minus(other: LedgerAmount): LedgerAmount = LedgerAmount(Math.subtractExact(micros, other.micros))

    operator fun unaryMinus(): LedgerAmount = LedgerAmount(Math.negateExact(micros))

    operator fun times(quantity: Long): LedgerAmount = LedgerAmount(Math.multiplyExact(micros, quantity))

    override fun compareTo(other: LedgerAmount): Int = micros.compareTo(other.micros)

    companion object {
        const val SCALE: Long = 1_000_000L
        val ZERO: LedgerAmount = LedgerAmount(0L)
    }
}
