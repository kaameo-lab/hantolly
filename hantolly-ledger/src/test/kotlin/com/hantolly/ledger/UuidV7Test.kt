// SPDX-FileCopyrightText: 2026 Jinsu Hong
// SPDX-License-Identifier: AGPL-3.0-only

package com.hantolly.ledger

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UuidV7Test {
    @Test
    fun `generates RFC 9562 version 7 variant 2 UUIDs in strictly ascending unsigned order`() {
        val generated = List(10_000) { UuidV7.generate() }
        assertEquals(10_000, generated.toSet().size)

        generated.forEach { uuid ->
            assertEquals(7, uuid.version())
            assertEquals(2, uuid.variant())
        }

        for (i in 1 until generated.size) {
            val prev = generated[i - 1]
            val curr = generated[i]
            assertTrue(
                compareUnsigned(prev, curr) < 0,
                "Expected strictly ascending UUIDv7 at index $i: prev=$prev, curr=$curr",
            )
        }
    }

    private fun compareUnsigned(a: UUID, b: UUID): Int {
        val hi = java.lang.Long.compareUnsigned(a.mostSignificantBits, b.mostSignificantBits)
        return if (hi != 0) hi else java.lang.Long.compareUnsigned(a.leastSignificantBits, b.leastSignificantBits)
    }
}
