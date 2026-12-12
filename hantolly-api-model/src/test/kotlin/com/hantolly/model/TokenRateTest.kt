package com.hantolly.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TokenRateTest {
    @Test
    fun `parses and formats per-token credit rates up to 12 fractional digits`() {
        assertEquals(0L, TokenRate.parsePerToken("0").microsPer1mTokens)
        assertEquals("0", TokenRate.parsePerToken("0").toPerTokenDecimalString())

        assertEquals(100_000_000L, TokenRate.parsePerToken("0.0001").microsPer1mTokens)
        assertEquals("0.0001", TokenRate.parsePerToken("0.0001").toPerTokenDecimalString())

        assertEquals(500_000_000L, TokenRate.parsePerToken("0.0005").microsPer1mTokens)
        assertEquals("0.0005", TokenRate.parsePerToken("0.0005").toPerTokenDecimalString())

        assertEquals(100_000L, TokenRate.parsePerToken("0.0000001").microsPer1mTokens)
        assertEquals("0.0000001", TokenRate.parsePerToken("0.0000001").toPerTokenDecimalString())

        assertEquals(1L, TokenRate.parsePerToken("0.000000000001").microsPer1mTokens)
        assertEquals("0.000000000001", TokenRate.parsePerToken("0.000000000001").toPerTokenDecimalString())
    }

    @Test
    fun `rejects invalid per-token rates`() {
        listOf("-0.0001", "1e-4", "01", ".1", "1.", "0.0000000000001", "", "abc").forEach { raw ->
            assertFailsWith<IllegalArgumentException>("Expected failure for '$raw'") {
                TokenRate.parsePerToken(raw)
            }
        }
    }
}
