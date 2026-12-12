package com.hantolly.metering

import com.hantolly.ledger.LedgerAmount
import com.hantolly.ledger.PriceNotFoundException
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

class PricingRuleRepository(
    private val jdbc: JdbcClient,
) {
    fun upsert(
        tenantId: UUID,
        rule: PricingRuleVersion,
    ): PricingRuleVersion {
        val configJson =
            if (rule.ruleType == PricingRuleType.MODEL_TOKEN_RATES) {
                MeteringJson.toJson(RuleConfigPayload(rates = rule.tokenRates.toSortedMap()))
            } else {
                "{}"
            }

        jdbc
            .sql(
                """
                INSERT INTO price_book (tenant_id, feature, credits_per_unit, effective_from, rule_type, rule_config)
                VALUES (:tenantId, :feature, :creditsPerUnit, :effectiveFrom, :ruleType, CAST(:ruleConfig AS jsonb))
                ON CONFLICT (tenant_id, feature, effective_from)
                DO UPDATE SET
                  credits_per_unit = EXCLUDED.credits_per_unit,
                  rule_type = EXCLUDED.rule_type,
                  rule_config = EXCLUDED.rule_config
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("feature", rule.feature)
            .param("creditsPerUnit", rule.creditsOrUnitPrice.micros)
            .param("effectiveFrom", OffsetDateTime.ofInstant(rule.effectiveFrom, ZoneOffset.UTC))
            .param("ruleType", rule.ruleType.name)
            .param("ruleConfig", configJson)
            .update()

        return rule
    }

    fun findEffective(
        tenantId: UUID,
        feature: String,
        at: Instant? = null,
    ): PricingRuleVersion {
        val query =
            if (at == null) {
                jdbc
                    .sql(
                        """
                        SELECT feature, credits_per_unit, effective_from, rule_type, rule_config::text AS rule_config_text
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
                        SELECT feature, credits_per_unit, effective_from, rule_type, rule_config::text AS rule_config_text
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
            .query { rs, _ -> mapRow(rs) }
            .optional()
            .orElseThrow { PriceNotFoundException(feature) }
    }

    fun findExactVersion(
        tenantId: UUID,
        feature: String,
        effectiveFrom: Instant,
    ): PricingRuleVersion =
        jdbc
            .sql(
                """
                SELECT feature, credits_per_unit, effective_from, rule_type, rule_config::text AS rule_config_text
                  FROM price_book
                 WHERE tenant_id = :tenantId AND feature = :feature AND effective_from = :effectiveFrom
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("feature", feature)
            .param("effectiveFrom", OffsetDateTime.ofInstant(effectiveFrom, ZoneOffset.UTC))
            .query { rs, _ -> mapRow(rs) }
            .optional()
            .orElseThrow { PriceNotFoundException(feature) }

    private fun mapRow(rs: ResultSet): PricingRuleVersion {
        val ruleType = PricingRuleType.valueOf(rs.getString("rule_type"))
        val tokenRates =
            if (ruleType == PricingRuleType.MODEL_TOKEN_RATES) {
                MeteringJson.fromJson<RuleConfigPayload>(rs.getString("rule_config_text")).rates
            } else {
                emptyMap()
            }
        return PricingRuleVersion(
            feature = rs.getString("feature"),
            ruleType = ruleType,
            creditsOrUnitPrice = LedgerAmount(rs.getLong("credits_per_unit")),
            tokenRates = tokenRates,
            effectiveFrom = rs.getTimestamp("effective_from").toInstant(),
        )
    }

    private data class RuleConfigPayload(
        val rates: Map<String, TokenCreditRate> = emptyMap(),
    )
}
