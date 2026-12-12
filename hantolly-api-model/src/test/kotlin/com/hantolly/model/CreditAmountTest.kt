package com.hantolly.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CreditAmountTest {
    @Test
    fun `parses and formats valid decimal strings without floating-point drift`() {
        assertEquals(0L, CreditAmount.parse("0").micros)
        assertEquals("0", CreditAmount.parse("0").toDecimalString())

        assertEquals(10_000_000L, CreditAmount.parse("10").micros)
        assertEquals("10", CreditAmount.parse("10").toDecimalString())

        assertEquals(125_000L, CreditAmount.parse("0.125").micros)
        assertEquals("0.125", CreditAmount.parse("0.125").toDecimalString())

        assertEquals(10_500_000L, CreditAmount.parse("10.50").micros)
        assertEquals("10.5", CreditAmount.parse("10.50").toDecimalString())

        assertEquals(1_000_001L, CreditAmount.parse("1.000001").micros)
        assertEquals("1.000001", CreditAmount.parse("1.000001").toDecimalString())

        assertEquals(1L, CreditAmount.parse("0.000001").micros)
        assertEquals("0.000001", CreditAmount.parse("0.000001").toDecimalString())

        assertEquals(999_999_999_999_999_999L, CreditAmount.parse("999999999999.999999").micros)
        assertEquals("999999999999.999999", CreditAmount.parse("999999999999.999999").toDecimalString())
    }

    @Test
    fun `rejects negative, scientific notation, leading zeros, and over-precision`() {
        listOf("-1", "1e3", "01", ".5", "1.", "1.2345678", "", "abc", "10.0000000").forEach { invalid ->
            assertFailsWith<IllegalArgumentException>("Expected failure for '$invalid'") {
                CreditAmount.parse(invalid)
            }
        }
    }
}
