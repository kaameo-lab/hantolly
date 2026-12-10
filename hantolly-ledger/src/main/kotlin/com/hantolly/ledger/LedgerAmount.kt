// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: AGPL-3.0-only

package com.hantolly.ledger

/**
 * Unit-agnostic ledger quantity scaled by 1,000 (1/1000 unit).
 * Keeps the ledger core reusable across credits, budgets, or currency units.
 */
@JvmInline
value class LedgerAmount(val micros: Long) : Comparable<LedgerAmount> {
    operator fun plus(other: LedgerAmount): LedgerAmount =
        LedgerAmount(Math.addExact(micros, other.micros))

    operator fun minus(other: LedgerAmount): LedgerAmount =
        LedgerAmount(Math.subtractExact(micros, other.micros))

    operator fun unaryMinus(): LedgerAmount =
        LedgerAmount(Math.negateExact(micros))

    operator fun times(quantity: Long): LedgerAmount =
        LedgerAmount(Math.multiplyExact(micros, quantity))

    override fun compareTo(other: LedgerAmount): Int = micros.compareTo(other.micros)

    companion object {
        val ZERO: LedgerAmount = LedgerAmount(0L)
    }
}
