package com.hantolly.metering

import com.hantolly.schema.jooq.tables.references.LLM_USAGE
import com.hantolly.schema.jooq.tables.references.REVENUE_EVENT
import com.hantolly.schema.jooq.tables.references.USAGE_EVENT
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import java.time.Instant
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
    val totalCostUsd: UsdMicros,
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
    val costUsd: UsdMicros,
    val costSource: CostSource,
    val occurredAt: Instant,
)

internal class UsageMeteringRepository(
    private val dsl: DSLContext,
) {
    fun currentTimestamp(): Instant =
        dsl
            .select(DSL.currentOffsetDateTime())
            .fetchSingle()
            .value1()
            .toInstant()

    fun insertUsageEvent(row: UsageEventInsertRow) {
        val u = USAGE_EVENT
        dsl
            .insertInto(u)
            .set(u.ID, row.id)
            .set(u.TENANT_ID, row.tenantId)
            .set(u.IDEMPOTENCY_KEY, row.idempotencyKey)
            .set(u.REQUEST_ID, row.requestId)
            .set(u.CUSTOMER_ID, row.customerId)
            .set(u.FEATURE, row.feature)
            .set(u.MEMBER_ID, row.memberId)
            .set(u.TAGS, JSONB.valueOf(row.tagsJson))
            .set(u.QUANTITY, row.quantity)
            .set(u.PRICE_RULE_TYPE, row.priceRuleType.name)
            .set(u.PRICE_EFFECTIVE_FROM, row.priceEffectiveFrom.toUtc())
            .set(u.RATED_CREDITS, row.ratedCreditsMicros)
            .set(u.EST_REVENUE_MINOR, row.estRevenueMinor)
            .set(u.TOTAL_COST_USD_MICRO, row.totalCostUsd.micros)
            .set(u.UNPRICED_CALLS, row.unpricedCalls)
            .set(u.OCCURRED_AT, row.occurredAt.toUtc())
            .execute()
    }

    fun insertLlmUsageIgnoreDuplicate(row: LlmUsageInsertRow): Boolean {
        val l = LLM_USAGE
        return dsl
            .insertInto(l)
            .set(l.TENANT_ID, row.tenantId)
            .set(l.SOURCE_EVENT_ID, row.sourceEventId)
            .set(l.USAGE_EVENT_ID, row.usageEventId)
            .set(l.REQUEST_ID, row.requestId)
            .set(l.CUSTOMER_ID, row.customerId)
            .set(l.MEMBER_ID, row.memberId)
            .set(l.FEATURE, row.feature)
            .set(l.NODE, row.node)
            .set(l.TAGS, JSONB.valueOf(row.tagsJson))
            .set(l.MODEL, row.model)
            .set(l.INPUT_TOKENS, row.inputTokens)
            .set(l.OUTPUT_TOKENS, row.outputTokens)
            .set(l.CACHE_READ_TOKENS, row.cacheReadTokens)
            .set(l.CACHE_WRITE_TOKENS, row.cacheWriteTokens)
            .set(l.RATED_CREDITS, row.ratedCreditsMicros)
            .set(l.MODEL_PRICE_EFFECTIVE_FROM, row.modelPriceEffectiveFrom?.toUtc())
            .set(l.COST_USD_MICRO, row.costUsd.micros)
            .set(l.COST_SOURCE, row.costSource.name)
            .set(l.OCCURRED_AT, row.occurredAt.toUtc())
            .onConflict(l.TENANT_ID, l.SOURCE_EVENT_ID)
            .doNothing()
            .execute() == 1
    }

    fun insertRevenueEventIgnoreDuplicate(
        tenantId: UUID,
        event: RevenueEventInput,
    ): Boolean {
        val r = REVENUE_EVENT
        return dsl
            .insertInto(r)
            .set(r.TENANT_ID, tenantId)
            .set(r.SOURCE_EVENT_ID, event.sourceEventId)
            .set(r.REQUEST_ID, event.requestId)
            .set(r.CUSTOMER_ID, event.customerId)
            .set(r.PLAN_CODE, event.planCode)
            .set(r.FEATURE, event.feature)
            .set(r.CREDITS, event.credits.micros)
            .set(r.EST_REVENUE_MINOR, event.estRevenueMinor)
            .set(r.OCCURRED_AT, event.occurredAt.toUtc())
            .onConflict(r.TENANT_ID, r.SOURCE_EVENT_ID)
            .doNothing()
            .execute() == 1
    }
}
