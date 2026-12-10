// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: Apache-2.0

package com.hantolly.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CreditAmountTest {
    @Test
    fun `parses and formats valid decimal strings without floating-point drift`() {
        assertEquals(0L, CreditAmount.parse("0").micros)
        assertEquals("0", CreditAmount.parse("0").toDecimalString())

        assertEquals(10_000L, CreditAmount.parse("10").micros)
        assertEquals("10", CreditAmount.parse("10").toDecimalString())

        assertEquals(125L, CreditAmount.parse("0.125").micros)
        assertEquals("0.125", CreditAmount.parse("0.125").toDecimalString())

        assertEquals(10_500L, CreditAmount.parse("10.50").micros)
        assertEquals("10.5", CreditAmount.parse("10.50").toDecimalString())

        assertEquals(1_001L, CreditAmount.parse("1.001").micros)
        assertEquals("1.001", CreditAmount.parse("1.001").toDecimalString())
    }

    @Test
    fun `rejects negative, scientific notation, leading zeros, and over-precision`() {
        listOf("-1", "1e3", "01", ".5", "1.", "1.2345", "", "abc", "10.0000").forEach { invalid ->
            assertFailsWith<IllegalArgumentException>("Expected failure for '$invalid'") {
                CreditAmount.parse(invalid)
            }
        }
    }
}
