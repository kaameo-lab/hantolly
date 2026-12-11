// SPDX-FileCopyrightText: 2026 Jinsu Hong
// SPDX-License-Identifier: AGPL-3.0-only

package com.hantolly.ledger

import java.security.SecureRandom
import java.util.UUID

/**
 * Monotonic RFC 9562 UUIDv7 generator (48-bit Unix ms + 4-bit version 7 + 12-bit monotonic sequence + 62-bit random).
 *
 * Guarantees strictly ascending UUID ordering even under high-concurrency virtual-thread bursts
 * within the same millisecond, preserving B-tree append locality and FIFO ORDER BY id semantics.
 */
object UuidV7 {
    private val random = SecureRandom()
    private val lock = Any()
    private var lastMs: Long = -1L
    private var seq: Int = 0

    fun generate(): UUID {
        val ms: Long
        val counter: Int
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (now > lastMs) {
                lastMs = now
                // Small random seed leaves ample monotonic headroom within the same millisecond
                seq = random.nextInt(256)
            } else {
                seq += 1
                if (seq > 0x0FFF) {
                    lastMs += 1L
                    seq = 0
                }
            }
            ms = lastMs
            counter = seq
        }

        val msb = (ms shl 16) or 0x7000L or (counter.toLong() and 0x0FFFL)
        val lsb = (random.nextLong() and 0x3FFF_FFFF_FFFF_FFFFL) or Long.MIN_VALUE
        return UUID(msb, lsb)
    }
}
