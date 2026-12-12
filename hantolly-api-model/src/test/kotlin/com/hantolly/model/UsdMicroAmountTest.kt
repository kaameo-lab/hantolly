package com.hantolly.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class UsdMicroAmountTest {
    @Test
    fun `parses and formats USD micro amounts without floating-point drift`() {
        assertEquals(0L, UsdMicroAmount.parse("0").micros)
        assertEquals("0", UsdMicroAmount.parse("0").toDecimalString())

        assertEquals(3_000_000L, UsdMicroAmount.parse("3").micros)
        assertEquals("3", UsdMicroAmount.parse("3").toDecimalString())

        assertEquals(150_000L, UsdMicroAmount.parse("0.15").micros)
        assertEquals("0.15", UsdMicroAmount.parse("0.15").toDecimalString())

        assertEquals(180L, UsdMicroAmount.parse("0.000180").micros)
        assertEquals("0.00018", UsdMicroAmount.parse("0.000180").toDecimalString())

        assertEquals(1L, UsdMicroAmount.parse("0.000001").micros)
        assertEquals("0.000001", UsdMicroAmount.parse("0.000001").toDecimalString())
    }

    @Test
    fun `rejects invalid USD micro amounts`() {
        listOf("-0.01", "1e-4", "01", ".5", "1.", "0.1234567", "", "abc").forEach { raw ->
            assertFailsWith<IllegalArgumentException>("Expected failure for '$raw'") {
                UsdMicroAmount.parse(raw)
            }
        }
    }
}
