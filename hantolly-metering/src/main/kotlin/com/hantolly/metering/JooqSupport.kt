package com.hantolly.metering

import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** jOOQ maps TIMESTAMPTZ to OffsetDateTime; the domain uses Instant. */
internal fun Instant.toUtc(): OffsetDateTime = OffsetDateTime.ofInstant(this, ZoneOffset.UTC)
