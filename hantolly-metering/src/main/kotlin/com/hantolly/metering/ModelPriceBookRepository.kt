package com.hantolly.metering

import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class ModelPriceBookRepository(
    private val jdbc: JdbcClient,
) {
    fun upsert(
        tenantId: UUID,
        price: ModelPriceVersion,
    ): ModelPriceVersion {
        jdbc
            .sql(
                """
                INSERT INTO model_price_book (
                  tenant_id, model,
                  input_usd_micro_per_1m, output_usd_micro_per_1m,
                  cache_read_usd_micro_per_1m, cache_write_usd_micro_per_1m,
                  effective_from
                )
                VALUES (
                  :tenantId, :model,
                  :inputPer1m, :outputPer1m,
                  :cacheReadPer1m, :cacheWritePer1m,
                  :effectiveFrom
                )
                ON CONFLICT (tenant_id, model, effective_from)
                DO UPDATE SET
                  input_usd_micro_per_1m = EXCLUDED.input_usd_micro_per_1m,
                  output_usd_micro_per_1m = EXCLUDED.output_usd_micro_per_1m,
                  cache_read_usd_micro_per_1m = EXCLUDED.cache_read_usd_micro_per_1m,
                  cache_write_usd_micro_per_1m = EXCLUDED.cache_write_usd_micro_per_1m
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("model", price.model)
            .param("inputPer1m", price.inputUsdPer1m.micros)
            .param("outputPer1m", price.outputUsdPer1m.micros)
            .param("cacheReadPer1m", price.cacheReadUsdPer1m.micros)
            .param("cacheWritePer1m", price.cacheWriteUsdPer1m.micros)
            .param("effectiveFrom", OffsetDateTime.ofInstant(price.effectiveFrom, ZoneOffset.UTC))
            .update()

        return price
    }

    fun findEffectiveOrNull(
        tenantId: UUID,
        model: String,
        at: Instant,
    ): ModelPriceVersion? =
        jdbc
            .sql(
                """
                SELECT model, input_usd_micro_per_1m, output_usd_micro_per_1m,
                       cache_read_usd_micro_per_1m, cache_write_usd_micro_per_1m, effective_from
                  FROM model_price_book
                 WHERE tenant_id = :tenantId AND model = :model AND effective_from <= :at
                 ORDER BY effective_from DESC
                 LIMIT 1
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("model", model)
            .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
            .query { rs, _ -> mapRow(rs) }
            .optional()
            .orElse(null)

    fun findExactVersionOrNull(
        tenantId: UUID,
        model: String,
        effectiveFrom: Instant,
    ): ModelPriceVersion? =
        jdbc
            .sql(
                """
                SELECT model, input_usd_micro_per_1m, output_usd_micro_per_1m,
                       cache_read_usd_micro_per_1m, cache_write_usd_micro_per_1m, effective_from
                  FROM model_price_book
                 WHERE tenant_id = :tenantId AND model = :model AND effective_from = :effectiveFrom
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("model", model)
            .param("effectiveFrom", OffsetDateTime.ofInstant(effectiveFrom, ZoneOffset.UTC))
            .query { rs, _ -> mapRow(rs) }
            .optional()
            .orElse(null)

    private fun mapRow(rs: ResultSet): ModelPriceVersion =
        ModelPriceVersion(
            model = rs.getString("model"),
            inputUsdPer1m = UsdMicros(rs.getLong("input_usd_micro_per_1m")),
            outputUsdPer1m = UsdMicros(rs.getLong("output_usd_micro_per_1m")),
            cacheReadUsdPer1m = UsdMicros(rs.getLong("cache_read_usd_micro_per_1m")),
            cacheWriteUsdPer1m = UsdMicros(rs.getLong("cache_write_usd_micro_per_1m")),
            effectiveFrom = rs.getTimestamp("effective_from").toInstant(),
        )
}
