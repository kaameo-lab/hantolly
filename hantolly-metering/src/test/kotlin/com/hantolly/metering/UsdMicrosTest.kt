package com.hantolly.metering

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UsdMicrosTest {
    @Test
    fun `rejects negative amounts with an Invalid USD message`() {
        val ex = assertFailsWith<IllegalArgumentException> { UsdMicros(-1L) }
        assertTrue(ex.message!!.startsWith("Invalid USD"))
    }

    @Test
    fun `adds exactly and fails on overflow instead of wrapping`() {
        assertEquals(UsdMicros(76_500L), UsdMicros(24_000L) + UsdMicros(52_500L))
        assertFailsWith<ArithmeticException> { UsdMicros(Long.MAX_VALUE) + UsdMicros(1L) }
    }
}
