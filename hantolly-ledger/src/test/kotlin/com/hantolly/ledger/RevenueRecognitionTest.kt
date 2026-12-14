package com.hantolly.ledger

import com.hantolly.core.LedgerAmount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RevenueRecognitionTest {
    @Test
    fun `cumulative floor recognition sums to exact paidMinor without rounding drift`() {
        val paidMinor = 9_900L
        val grantedMicros = 1_000L * LedgerAmount.SCALE // 1,000 units
        var consumed = 0L
        var recognized = 0L
        var sumOfDeltas = 0L

        repeat(1_000) {
            consumed += LedgerAmount.SCALE // 1 unit at a time
            val (nextRecognized, delta) =
                RevenueRecognition.incrementalRecognizedMinor(
                    paidMinor = paidMinor,
                    previousRecognizedMinor = recognized,
                    newConsumedMicros = consumed,
                    grantedMicros = grantedMicros,
                )
            assertTrue(delta == 9L || delta == 10L)
            recognized = nextRecognized
            sumOfDeltas += delta
        }

        assertEquals(paidMinor, recognized)
        assertEquals(paidMinor, sumOfDeltas)
    }

    @Test
    fun `promo lot with zero paidMinor always recognizes zero`() {
        val (next, delta) =
            RevenueRecognition.incrementalRecognizedMinor(
                paidMinor = 0L,
                previousRecognizedMinor = 0L,
                newConsumedMicros = 500_000L,
                grantedMicros = LedgerAmount.SCALE,
            )
        assertEquals(0L, next)
        assertEquals(0L, delta)
    }

    @Test
    fun `handles large amounts without Long overflow`() {
        val paidMinor = 10_000_000_000L // 10B KRW
        val grantedMicros = 1_000_000_000L * LedgerAmount.SCALE // 1B units
        val result =
            RevenueRecognition.cumulativeRecognizedMinor(
                paidMinor = paidMinor,
                consumedMicros = grantedMicros,
                grantedMicros = grantedMicros,
            )
        assertEquals(paidMinor, result)
    }
}
