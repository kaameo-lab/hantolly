package com.hantolly.metering

import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class DisplayExchangeRateRepository(
    private val jdbc: JdbcClient,
) {
    fun upsert(
        tenantId: UUID,
        rate: DisplayExchangeRate,
    ): DisplayExchangeRate {
        jdbc
            .sql(
                """
                INSERT INTO display_exchange_rate (tenant_id, effective_from, minor_per_usd)
                VALUES (:tenantId, :effectiveFrom, :minorPerUsd)
                ON CONFLICT (tenant_id, effective_from)
                DO UPDATE SET minor_per_usd = EXCLUDED.minor_per_usd
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("effectiveFrom", OffsetDateTime.ofInstant(rate.effectiveFrom, ZoneOffset.UTC))
            .param("minorPerUsd", rate.minorPerUsd)
            .update()
        return rate
    }

    /** Rates that apply to some instant in [from, to): the one in effect at [from] plus any that start inside the range. */
    fun findApplicable(
        tenantId: UUID,
        from: Instant,
        to: Instant,
    ): List<DisplayExchangeRate> =
        jdbc
            .sql(
                """
                SELECT effective_from, minor_per_usd
                  FROM display_exchange_rate
                 WHERE tenant_id = :tenantId
                   AND effective_from < :to
                   AND effective_from >= COALESCE(
                     (SELECT MAX(effective_from) FROM display_exchange_rate
                       WHERE tenant_id = :tenantId AND effective_from <= :from),
                     '-infinity'::timestamptz)
                 ORDER BY effective_from ASC
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("from", OffsetDateTime.ofInstant(from, ZoneOffset.UTC))
            .param("to", OffsetDateTime.ofInstant(to, ZoneOffset.UTC))
            .query { rs, _ ->
                DisplayExchangeRate(
                    effectiveFrom = rs.getTimestamp("effective_from").toInstant(),
                    minorPerUsd = rs.getBigDecimal("minor_per_usd"),
                )
            }.list()
}
