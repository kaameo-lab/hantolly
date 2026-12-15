package com.hantolly.ledger

import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record
import org.jooq.Table
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import org.jooq.types.DayToSecond
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** jOOQ maps TIMESTAMPTZ to OffsetDateTime; the domain uses Instant. */
internal fun Instant.toUtc(): OffsetDateTime = OffsetDateTime.ofInstant(this, ZoneOffset.UTC)

/** The transaction's `now()`, so every time comparison uses the database clock. */
internal fun dbNow(): Field<OffsetDateTime?> = DSL.currentOffsetDateTime()

/** `now() + interval 'N days'`: calendar days, so a DST change in the session time zone shifts it like the old SQL. */
internal fun dbNowPlusDays(days: Long): Field<OffsetDateTime?> = dbNow().plus(DayToSecond.valueOf(Duration.ofDays(days)))

/**
 * `now() + make_interval(secs => N)`: exact elapsed seconds. jOOQ's DayToSecond would fold 86400 s into a
 * "1 day" interval, which PostgreSQL adds as a calendar day.
 */
internal fun dbNowPlusSeconds(seconds: Long): Field<OffsetDateTime?> =
    DSL.field("({0} + make_interval(secs => {1}))", SQLDataType.TIMESTAMPWITHTIMEZONE, dbNow(), DSL.`val`(seconds.toDouble()))

/** `COALESCE(SUM([field]), 0)` over the rows of [table] matching [conditions]. */
internal fun DSLContext.sumOrZero(
    field: Field<Long?>,
    table: Table<*>,
    vararg conditions: Condition,
): Long =
    select(DSL.coalesce(DSL.sum(field), BigDecimal.ZERO))
        .from(table)
        .where(*conditions)
        .fetchSingle()
        .value1()
        .longValueExact()

/** [instant] if given, otherwise the database's `now()`; for timestamp columns a caller may leave unset. */
internal fun Field<OffsetDateTime?>.valueOrDbNow(instant: Instant?): Field<OffsetDateTime?> =
    DSL.coalesce(DSL.`val`(instant?.toUtc(), this), dbNow())

/** Reads a column the schema declares NOT NULL; generated fields are nullable even then. */
internal fun <T : Any> Record.req(field: Field<T?>): T = requireNotNull(get(field)) { "${field.name} is NULL" }
