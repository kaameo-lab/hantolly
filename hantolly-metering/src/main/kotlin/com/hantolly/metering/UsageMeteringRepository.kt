package com.hantolly.metering

import org.springframework.jdbc.core.SqlParameterValue
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

internal data class UsageEventInsertRow(
    val id: UUID,
    val tenantId: UUID,
    val idempotencyKey: String,
    val requestId: String?,
    val customerId: String,
    val feature: String,
    val memberId: String?,
    val tagsJson: String,
    val quantity: Long?,
    val priceRuleType: PricingRuleType,
    val priceEffectiveFrom: Instant,
    val ratedCreditsMicros: Long,
    val estRevenueMinor: Long,
    val totalCostUsdMicro: Long,
    val unpricedCalls: Int,
    val occurredAt: Instant,
)

internal data class LlmUsageInsertRow(
    val tenantId: UUID,
    val sourceEventId: String,
    val usageEventId: UUID?,
    val requestId: String?,
    val customerId: String?,
    val memberId: String?,
    val feature: String?,
    val node: String?,
    val tagsJson: String,
    val model: String,
    val inputTokens: Long,
    val outputTokens: Long,
    val cacheReadTokens: Long,
    val cacheWriteTokens: Long,
    val ratedCreditsMicros: Long,
    val modelPriceEffectiveFrom: Instant?,
    val costUsdMicro: Long,
    val costSource: CostSource,
    val occurredAt: Instant,
)

internal class UsageMeteringRepository(
    private val jdbc: JdbcClient,
) {
    fun currentTimestamp(): Instant =
        jdbc
            .sql("SELECT now() AS ts")
            .query { rs, _ -> rs.getTimestamp("ts").toInstant() }
            .single()

    fun insertUsageEvent(row: UsageEventInsertRow) {
        jdbc
            .sql(
                """
                INSERT INTO usage_event (
                  id, tenant_id, idempotency_key, request_id, customer_id, feature, member_id,
                  tags, quantity, price_rule_type, price_effective_from,
                  rated_credits, est_revenue_minor, total_cost_usd_micro, unpriced_calls, occurred_at
                )
                VALUES (
                  :id, :tenantId, :idemKey, :requestId, :customerId, :feature, :memberId,
                  CAST(:tags AS jsonb), :quantity, :ruleType, :priceFrom,
                  :ratedCredits, :estRevenueMinor, :totalCostUsdMicro, :unpricedCalls, :occurredAt
                )
                """.trimIndent(),
            ).param("id", row.id)
            .param("tenantId", row.tenantId)
            .param("idemKey", row.idempotencyKey)
            .param("requestId", SqlParameterValue(Types.VARCHAR, row.requestId))
            .param("customerId", row.customerId)
            .param("feature", row.feature)
            .param("memberId", SqlParameterValue(Types.VARCHAR, row.memberId))
            .param("tags", row.tagsJson)
            .param("quantity", SqlParameterValue(Types.BIGINT, row.quantity))
            .param("ruleType", row.priceRuleType.name)
            .param("priceFrom", OffsetDateTime.ofInstant(row.priceEffectiveFrom, ZoneOffset.UTC))
            .param("ratedCredits", row.ratedCreditsMicros)
            .param("estRevenueMinor", row.estRevenueMinor)
            .param("totalCostUsdMicro", row.totalCostUsdMicro)
            .param("unpricedCalls", row.unpricedCalls)
            .param("occurredAt", OffsetDateTime.ofInstant(row.occurredAt, ZoneOffset.UTC))
            .update()
    }

    fun insertLlmUsageIgnoreDuplicate(row: LlmUsageInsertRow): Boolean =
        jdbc
            .sql(
                """
                INSERT INTO llm_usage (
                  tenant_id, source_event_id, usage_event_id, request_id, customer_id, member_id,
                  feature, node, tags, model,
                  input_tokens, output_tokens, cache_read_tokens, cache_write_tokens,
                  rated_credits, model_price_effective_from, cost_usd_micro, cost_source, occurred_at
                )
                VALUES (
                  :tenantId, :sourceEventId, :usageEventId, :requestId, :customerId, :memberId,
                  :feature, :node, CAST(:tags AS jsonb), :model,
                  :inputTokens, :outputTokens, :cacheReadTokens, :cacheWriteTokens,
                  :ratedCredits, :modelPriceFrom, :costUsdMicro, :costSource, :occurredAt
                )
                ON CONFLICT (tenant_id, source_event_id) DO NOTHING
                """.trimIndent(),
            ).param("tenantId", row.tenantId)
            .param("sourceEventId", row.sourceEventId)
            .param("usageEventId", SqlParameterValue(Types.OTHER, row.usageEventId))
            .param("requestId", SqlParameterValue(Types.VARCHAR, row.requestId))
            .param("customerId", SqlParameterValue(Types.VARCHAR, row.customerId))
            .param("memberId", SqlParameterValue(Types.VARCHAR, row.memberId))
            .param("feature", SqlParameterValue(Types.VARCHAR, row.feature))
            .param("node", SqlParameterValue(Types.VARCHAR, row.node))
            .param("tags", row.tagsJson)
            .param("model", row.model)
            .param("inputTokens", row.inputTokens)
            .param("outputTokens", row.outputTokens)
            .param("cacheReadTokens", row.cacheReadTokens)
            .param("cacheWriteTokens", row.cacheWriteTokens)
            .param("ratedCredits", row.ratedCreditsMicros)
            .param(
                "modelPriceFrom",
                SqlParameterValue(
                    Types.TIMESTAMP_WITH_TIMEZONE,
                    row.modelPriceEffectiveFrom?.let { OffsetDateTime.ofInstant(it, ZoneOffset.UTC) },
                ),
            ).param("costUsdMicro", row.costUsdMicro)
            .param("costSource", row.costSource.name)
            .param("occurredAt", OffsetDateTime.ofInstant(row.occurredAt, ZoneOffset.UTC))
            .update() == 1

    fun insertRevenueEventIgnoreDuplicate(
        tenantId: UUID,
        event: RevenueEventInput,
    ): Boolean =
        jdbc
            .sql(
                """
                INSERT INTO revenue_event (
                  tenant_id, source_event_id, request_id, customer_id, plan_code, feature,
                  credits, est_revenue_minor, occurred_at
                )
                VALUES (
                  :tenantId, :sourceEventId, :requestId, :customerId, :planCode, :feature,
                  :credits, :estRevenueMinor, :occurredAt
                )
                ON CONFLICT (tenant_id, source_event_id) DO NOTHING
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("sourceEventId", event.sourceEventId)
            .param("requestId", SqlParameterValue(Types.VARCHAR, event.requestId))
            .param("customerId", event.customerId)
            .param("planCode", SqlParameterValue(Types.VARCHAR, event.planCode))
            .param("feature", event.feature)
            .param("credits", event.credits.micros)
            .param("estRevenueMinor", event.estRevenueMinor)
            .param("occurredAt", OffsetDateTime.ofInstant(event.occurredAt, ZoneOffset.UTC))
            .update() == 1
}
