package com.hantolly.ledger

import org.jooq.Field
import org.jooq.Record
import org.jooq.impl.DSL
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** jOOQ maps TIMESTAMPTZ to OffsetDateTime; the domain uses Instant. */
internal fun Instant.toUtc(): OffsetDateTime = OffsetDateTime.ofInstant(this, ZoneOffset.UTC)

/** The transaction's `now()`, so every time comparison uses the database clock. */
internal fun dbNow(): Field<OffsetDateTime?> = DSL.currentOffsetDateTime()

/** [instant] if given, otherwise the database's `now()`; for timestamp columns a caller may leave unset. */
internal fun Field<OffsetDateTime?>.valueOrDbNow(instant: Instant?): Field<OffsetDateTime?> =
    DSL.coalesce(DSL.`val`(instant?.toUtc(), this), dbNow())

/** Reads a column the schema declares NOT NULL; generated fields are nullable even then. */
internal fun <T : Any> Record.req(field: Field<T?>): T = requireNotNull(get(field)) { "${field.name} is NULL" }
