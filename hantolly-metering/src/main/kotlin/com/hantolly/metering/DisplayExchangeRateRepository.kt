package com.hantolly.metering

import com.hantolly.schema.jooq.tables.references.DISPLAY_EXCHANGE_RATE
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.Instant
import java.util.UUID

class DisplayExchangeRateRepository(
    private val dsl: DSLContext,
) {
    fun upsert(
        tenantId: UUID,
        rate: DisplayExchangeRate,
    ): DisplayExchangeRate {
        val d = DISPLAY_EXCHANGE_RATE
        dsl
            .insertInto(d)
            .set(d.TENANT_ID, tenantId)
            .set(d.EFFECTIVE_FROM, rate.effectiveFrom.toUtc())
            .set(d.MINOR_PER_USD, rate.minorPerUsd)
            .onConflict(d.TENANT_ID, d.EFFECTIVE_FROM)
            .doUpdate()
            .set(d.MINOR_PER_USD, DSL.excluded(d.MINOR_PER_USD))
            .execute()
        return rate
    }

    /** Rates that apply to some instant in [from, to): the one in effect at [from] plus any that start inside the range. */
    fun findApplicable(
        tenantId: UUID,
        from: Instant,
        to: Instant,
    ): List<DisplayExchangeRate> {
        val d = DISPLAY_EXCHANGE_RATE
        val inEffectAtFrom =
            DSL.field(
                DSL
                    .select(DSL.max(d.EFFECTIVE_FROM))
                    .from(d)
                    .where(d.TENANT_ID.eq(tenantId), d.EFFECTIVE_FROM.le(from.toUtc())),
            )
        return dsl
            .selectFrom(d)
            .where(
                d.TENANT_ID.eq(tenantId),
                d.EFFECTIVE_FROM.lt(to.toUtc()),
                d.EFFECTIVE_FROM.ge(inEffectAtFrom).or(inEffectAtFrom.isNull),
            ).orderBy(d.EFFECTIVE_FROM.asc())
            .fetch { DisplayExchangeRate(effectiveFrom = it.effectiveFrom.toInstant(), minorPerUsd = it.minorPerUsd) }
    }
}
