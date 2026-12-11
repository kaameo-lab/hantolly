package com.hantolly.metering

import java.security.MessageDigest

object IdempotencyHasher {
    fun sha256(payload: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(payload)

    fun sha256(payload: String): ByteArray =
        sha256(payload.toByteArray(Charsets.UTF_8))
}
