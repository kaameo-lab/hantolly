package com.hantolly.metering

import com.hantolly.ledger.LedgerAmount
import com.hantolly.ledger.PriceNotFoundException
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

data class EffectivePrice(
    val feature: String,
    val unitPrice: LedgerAmount,
    val effectiveFrom: Instant,
)

class PriceBookRepository(
    private val jdbc: JdbcClient,
) {
    fun upsert(
        tenantId: UUID,
        feature: String,
        unitPrice: LedgerAmount,
        effectiveFrom: Instant,
    ): EffectivePrice {
        require(unitPrice.micros >= 0) { "unitPrice must be non-negative" }
        jdbc
            .sql(
                """
                INSERT INTO price_book (tenant_id, feature, credits_per_unit, effective_from)
                VALUES (:tenantId, :feature, :price, :effectiveFrom)
                ON CONFLICT (tenant_id, feature, effective_from)
                DO UPDATE SET credits_per_unit = EXCLUDED.credits_per_unit
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("feature", feature)
            .param("price", unitPrice.micros)
            .param("effectiveFrom", OffsetDateTime.ofInstant(effectiveFrom, ZoneOffset.UTC))
            .update()

        return EffectivePrice(feature, unitPrice, effectiveFrom)
    }

    fun findEffective(
        tenantId: UUID,
        feature: String,
        at: Instant? = null,
    ): EffectivePrice {
        val query =
            if (at == null) {
                jdbc
                    .sql(
                        """
                        SELECT credits_per_unit, effective_from
                          FROM price_book
                         WHERE tenant_id = :tenantId AND feature = :feature AND effective_from <= now()
                         ORDER BY effective_from DESC
                         LIMIT 1
                        """.trimIndent(),
                    ).param("tenantId", tenantId)
                    .param("feature", feature)
            } else {
                jdbc
                    .sql(
                        """
                        SELECT credits_per_unit, effective_from
                          FROM price_book
                         WHERE tenant_id = :tenantId AND feature = :feature AND effective_from <= :at
                         ORDER BY effective_from DESC
                         LIMIT 1
                        """.trimIndent(),
                    ).param("tenantId", tenantId)
                    .param("feature", feature)
                    .param("at", OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
            }

        return query
            .query { rs, _ ->
                EffectivePrice(
                    feature = feature,
                    unitPrice = LedgerAmount(rs.getLong("credits_per_unit")),
                    effectiveFrom = rs.getTimestamp("effective_from").toInstant(),
                )
            }.optional()
            .orElseThrow { PriceNotFoundException(feature) }
    }
}
