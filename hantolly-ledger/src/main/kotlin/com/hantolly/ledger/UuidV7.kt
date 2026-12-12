package com.hantolly.ledger

import java.util.UUID
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

/**
 * Monotonic RFC 9562 UUIDv7 generator backed by Kotlin stdlib's [Uuid.generateV7].
 *
 * Isolates [ExperimentalUuidApi] opt-in and converts to [java.util.UUID] for JDBC compatibility.
 */
object UuidV7 {
    @OptIn(ExperimentalUuidApi::class)
    fun generate(): UUID = Uuid.generateV7().toJavaUuid()
}
