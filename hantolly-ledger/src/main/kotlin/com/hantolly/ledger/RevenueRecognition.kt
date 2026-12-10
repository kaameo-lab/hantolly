// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: AGPL-3.0-only

package com.hantolly.ledger

import java.math.BigInteger

/**
 * Cumulative-floor revenue recognition per lot so rounding errors never drift across
 * thousands of micro-consumptions. Uses BigInteger internally to avoid Long multiplication overflow.
 */
object RevenueRecognition {
    fun cumulativeRecognizedMinor(
        paidMinor: Long,
        consumedMicros: Long,
        grantedMicros: Long,
    ): Long {
        require(paidMinor >= 0) { "paidMinor must be >= 0" }
        require(grantedMicros > 0) { "grantedMicros must be > 0" }
        require(consumedMicros in 0..grantedMicros) {
            "consumedMicros ($consumedMicros) must be in 0..$grantedMicros"
        }
        if (paidMinor == 0L || consumedMicros == 0L) return 0L
        return BigInteger.valueOf(paidMinor)
            .multiply(BigInteger.valueOf(consumedMicros))
            .divide(BigInteger.valueOf(grantedMicros))
            .longValueExact()
    }

    fun incrementalRecognizedMinor(
        paidMinor: Long,
        previousRecognizedMinor: Long,
        newConsumedMicros: Long,
        grantedMicros: Long,
    ): Pair<Long, Long> {
        val newCumulative = cumulativeRecognizedMinor(paidMinor, newConsumedMicros, grantedMicros)
        val delta = newCumulative - previousRecognizedMinor
        require(delta >= 0) {
            "Recognized revenue cannot decrease: previous=$previousRecognizedMinor, new=$newCumulative"
        }
        return newCumulative to delta
    }
}
