package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import com.hantolly.schema.jooq.tables.references.CUSTOMER
import com.hantolly.schema.jooq.tables.references.DISPLAY_EXCHANGE_RATE
import com.hantolly.schema.jooq.tables.references.LLM_USAGE
import com.hantolly.schema.jooq.tables.references.REVENUE_EVENT
import com.hantolly.schema.jooq.tables.references.USAGE_EVENT
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.JSONB
import org.jooq.Record
import org.jooq.Table
import org.jooq.impl.DSL
import org.jooq.impl.SQLDataType
import java.math.BigDecimal
import java.time.OffsetDateTime
import java.util.UUID

/**
 * Margin per group: request counts, rated credits, revenue (Estimated Revenue overridden by Revenue Events per request),
 * USD LLM cost, and that cost converted at the Display Exchange Rate in effect when each request occurred (ADR-0007).
 */
class MarginQueryRepository(
    private val dsl: DSLContext,
) {
    fun query(query: MarginQuery): List<MarginRow> =
        when (val group = query.groupBy) {
            MarginGroupBy.Node -> {
                queryByNode(query)
            }

            MarginGroupBy.Feature -> {
                queryByUsageEventGroup(query) { it.str(FEATURE) }
            }

            MarginGroupBy.Customer -> {
                queryByUsageEventGroup(query) { it.str(CUSTOMER_ID) }
            }

            MarginGroupBy.Plan -> {
                queryByUsageEventGroup(query) { DSL.coalesce(it.str(PLAN_CODE), DSL.inline("(unassigned)")) }
            }

            is MarginGroupBy.Tag -> {
                queryByUsageEventGroup(query) {
                    DSL.coalesce(
                        DSL.jsonbGetAttributeAsText(requireNotNull(it.field(TAGS, JSONB::class.java)), DSL.value(group.key)),
                        DSL.inline("(untagged)"),
                    )
                }
            }
        }

    /** Groups usage events plus LLM calls reported without one (standalone batch usage). */
    private fun queryByUsageEventGroup(
        query: MarginQuery,
        groupKeyOf: (Table<*>) -> Field<String?>,
    ): List<MarginRow> {
        val ue = USAGE_EVENT.`as`("ue")
        val c = CUSTOMER.`as`("c")
        val filtered =
            DSL
                .select(
                    ue.ID,
                    ue.REQUEST_ID,
                    ue.CUSTOMER_ID,
                    ue.FEATURE,
                    ue.TAGS,
                    ue.RATED_CREDITS,
                    ue.EST_REVENUE_MINOR,
                    ue.TOTAL_COST_USD_MICRO,
                    ue.UNPRICED_CALLS,
                    ue.OCCURRED_AT,
                    c.PLAN_CODE,
                    requestRowNumber(ue.REQUEST_ID, ue.ID),
                ).from(ue)
                .leftJoin(c)
                .on(c.TENANT_ID.eq(ue.TENANT_ID), c.CUSTOMER_ID.eq(ue.CUSTOMER_ID))
                .where(
                    ue.TENANT_ID.eq(query.tenantId),
                    ue.OCCURRED_AT.ge(query.from.toUtc()),
                    ue.OCCURRED_AT.lt(query.to.toUtc()),
                    optionalEq(ue.FEATURE, query.feature),
                    optionalEq(ue.CUSTOMER_ID, query.customerId),
                    optionalEq(ue.MEMBER_ID, query.memberId),
                ).asTable("u")

        val revenueByRequest = revenueOverrides(query.tenantId)
        val callCount =
            DSL
                .field(
                    DSL
                        .selectCount()
                        .from(LLM_USAGE)
                        .where(LLM_USAGE.USAGE_EVENT_ID.eq(filtered.field(ue.ID))),
                ).cast(SQLDataType.BIGINT)
        val effective =
            DSL
                .select(
                    *filtered.fields(),
                    effectiveRevenue(filtered, revenueByRequest).`as`(EFFECTIVE_REVENUE),
                    callCount.`as`(CALL_COUNT),
                    rateInEffectAt(query.tenantId, filtered.time(OCCURRED_AT)).`as`(DISPLAY_RATE),
                ).from(filtered)
                .leftJoin(revenueByRequest)
                .on(revenueByRequest.str(REQUEST_ID).eq(filtered.str(REQUEST_ID)))
                .asTable("e")

        val l = LLM_USAGE.`as`("lu")
        val c2 = CUSTOMER.`as`("c2")
        val standalone =
            DSL
                .select(
                    DSL.coalesce(l.FEATURE, DSL.inline("(unattributed)")).`as`(FEATURE),
                    DSL.coalesce(l.CUSTOMER_ID, DSL.inline("(unattributed)")).`as`(CUSTOMER_ID),
                    c2.PLAN_CODE.`as`(PLAN_CODE),
                    l.TAGS.`as`(TAGS),
                    l.COST_USD_MICRO.`as`(COST_USD_MICRO),
                    DSL
                        .`when`(l.COST_SOURCE.eq(CostSource.UNPRICED.name), DSL.inline(1L))
                        .otherwise(DSL.inline(0L))
                        .`as`(UNPRICED_FLAG),
                    rateInEffectAt(query.tenantId, l.OCCURRED_AT).`as`(DISPLAY_RATE),
                ).from(l)
                .leftJoin(c2)
                .on(c2.TENANT_ID.eq(l.TENANT_ID), c2.CUSTOMER_ID.eq(l.CUSTOMER_ID))
                .where(
                    l.TENANT_ID.eq(query.tenantId),
                    l.USAGE_EVENT_ID.isNull,
                    l.OCCURRED_AT.ge(query.from.toUtc()),
                    l.OCCURRED_AT.lt(query.to.toUtc()),
                    optionalEq(l.FEATURE, query.feature),
                    optionalEq(l.CUSTOMER_ID, query.customerId),
                    optionalEq(l.MEMBER_ID, query.memberId),
                ).asTable("s")

        val eCost = effective.long(TOTAL_COST_USD_MICRO)
        val eRate = effective.decimal(DISPLAY_RATE)
        val pricedCalls = effective.long(CALL_COUNT).minus(effective.int(UNPRICED_CALLS).cast(SQLDataType.BIGINT))
        val fromUsageEvents =
            DSL
                .select(
                    groupKeyOf(effective).`as`(GROUP_KEY),
                    DSL.inline(1L).`as`(REQ_CNT),
                    effective.long(CALL_COUNT).`as`(LLM_CNT),
                    effective.long(RATED_CREDITS).`as`(CREDITS),
                    effective.long(EFFECTIVE_REVENUE).`as`(REV_MINOR),
                    eCost.`as`(COST_MICRO),
                    effective.int(UNPRICED_CALLS).cast(SQLDataType.BIGINT).`as`(UNPRICED_CNT),
                    convertedCost(eCost, eRate).`as`(COST_MINOR),
                    DSL
                        .`when`(eRate.isNull.and(eCost.gt(0L)), pricedCalls)
                        .otherwise(DSL.inline(0L))
                        .`as`(UNCONVERTED_CNT),
                ).from(effective)

        val sCost = standalone.long(COST_USD_MICRO)
        val sRate = standalone.decimal(DISPLAY_RATE)
        val fromStandaloneCalls =
            DSL
                .select(
                    groupKeyOf(standalone).`as`(GROUP_KEY),
                    DSL.inline(0L).`as`(REQ_CNT),
                    DSL.inline(1L).`as`(LLM_CNT),
                    DSL.inline(0L).`as`(CREDITS),
                    DSL.inline(0L).`as`(REV_MINOR),
                    sCost.`as`(COST_MICRO),
                    standalone.long(UNPRICED_FLAG).`as`(UNPRICED_CNT),
                    convertedCost(sCost, sRate).`as`(COST_MINOR),
                    DSL
                        .`when`(sRate.isNull.and(sCost.gt(0L)), DSL.inline(1L))
                        .otherwise(DSL.inline(0L))
                        .`as`(UNCONVERTED_CNT),
                ).from(standalone)

        val combined = fromUsageEvents.unionAll(fromStandaloneCalls).asTable("combined")
        val groupKey = combined.str(GROUP_KEY)
        val unconverted = sumLong(combined.long(UNCONVERTED_CNT))
        val costMicro = sumLong(combined.long(COST_MICRO))
        return dsl
            .select(
                groupKey,
                sumLong(combined.long(REQ_CNT)).`as`(REQUESTS),
                sumLong(combined.long(LLM_CNT)).`as`(LLM_CALLS),
                sumLong(combined.long(CREDITS)).`as`(RATED_CREDITS),
                sumLong(combined.long(REV_MINOR)).`as`(EST_REVENUE_MINOR),
                costMicro.`as`(COST_USD_MICRO),
                sumLong(combined.long(UNPRICED_CNT)).`as`(UNPRICED_CALLS),
                unconverted.`as`(UNCONVERTED_CALLS),
                totalConvertedCost(unconverted.gt(0L), combined.decimal(COST_MINOR)).`as`(COST_MINOR),
            ).from(combined)
            .groupBy(groupKey)
            .orderBy(costMicro.desc(), groupKey.asc())
            .fetch { it.toMarginRow() }
    }

    /** Groups LLM calls by Node; revenue is attributed to nodes only for MODEL_TOKEN_RATES usage events. */
    private fun queryByNode(query: MarginQuery): List<MarginRow> {
        val ue = USAGE_EVENT.`as`("ue")
        val filtered =
            DSL
                .select(
                    ue.ID,
                    ue.REQUEST_ID,
                    ue.PRICE_RULE_TYPE,
                    ue.RATED_CREDITS,
                    ue.EST_REVENUE_MINOR,
                    requestRowNumber(ue.REQUEST_ID, ue.ID),
                ).from(ue)
                .where(ue.TENANT_ID.eq(query.tenantId), ue.OCCURRED_AT.ge(query.from.toUtc()), ue.OCCURRED_AT.lt(query.to.toUtc()))
                .asTable("u")
        val revenueByRequest = revenueOverrides(query.tenantId)
        val effective =
            DSL
                .select(
                    filtered.field(ue.ID),
                    filtered.field(ue.PRICE_RULE_TYPE),
                    filtered.field(ue.RATED_CREDITS),
                    effectiveRevenue(filtered, revenueByRequest).`as`(EFFECTIVE_REVENUE),
                ).from(filtered)
                .leftJoin(revenueByRequest)
                .on(revenueByRequest.str(REQUEST_ID).eq(filtered.str(REQUEST_ID)))
                .asTable("eu")

        val lu = LLM_USAGE.`as`("lu")
        val calls =
            DSL
                .select(
                    lu.USAGE_EVENT_ID,
                    lu.NODE,
                    lu.RATED_CREDITS,
                    lu.COST_USD_MICRO,
                    lu.COST_SOURCE,
                    rateInEffectAt(query.tenantId, lu.OCCURRED_AT).`as`(DISPLAY_RATE),
                ).from(lu)
                .where(
                    lu.TENANT_ID.eq(query.tenantId),
                    lu.OCCURRED_AT.ge(query.from.toUtc()),
                    lu.OCCURRED_AT.lt(query.to.toUtc()),
                    optionalEq(lu.FEATURE, query.feature),
                    optionalEq(lu.CUSTOMER_ID, query.customerId),
                    optionalEq(lu.MEMBER_ID, query.memberId),
                ).asTable("l")

        val groupKey = DSL.coalesce(calls.str(NODE), DSL.inline("(unattributed)"))
        val eventId = requireNotNull(effective.field(ue.ID))
        val callEventId = requireNotNull(calls.field(lu.USAGE_EVENT_ID))
        val eventCredits = effective.long(RATED_CREDITS)
        val callCredits = calls.long(RATED_CREDITS)
        val callCost = calls.long(COST_USD_MICRO)
        val rate = calls.decimal(DISPLAY_RATE)
        val attributedRevenue =
            DSL
                .`when`(
                    eventCredits.gt(0L),
                    DSL.floor(
                        effective
                            .long(EFFECTIVE_REVENUE)
                            .cast(SQLDataType.NUMERIC)
                            .mul(callCredits.cast(SQLDataType.NUMERIC))
                            .div(eventCredits.cast(SQLDataType.NUMERIC)),
                    ),
                ).otherwise(BigDecimal.ZERO)
        val notTokenRated = eventId.isNull.or(effective.str(PRICE_RULE_TYPE).ne(PricingRuleType.MODEL_TOKEN_RATES.name))
        val unconvertedCall = rate.isNull.and(callCost.gt(0L))
        val costMicro = sumLong(callCost)
        return dsl
            .select(
                groupKey.`as`(GROUP_KEY),
                DSL.countDistinct(callEventId).cast(SQLDataType.BIGINT).`as`(REQUESTS),
                DSL.count().cast(SQLDataType.BIGINT).`as`(LLM_CALLS),
                sumLong(callCredits).`as`(RATED_CREDITS),
                DSL
                    .`when`(DSL.boolOr(notTokenRated), DSL.castNull(SQLDataType.BIGINT))
                    .otherwise(DSL.sum(attributedRevenue).cast(SQLDataType.BIGINT))
                    .`as`(EST_REVENUE_MINOR),
                costMicro.`as`(COST_USD_MICRO),
                sumLong(DSL.`when`(calls.str(COST_SOURCE).eq(CostSource.UNPRICED.name), DSL.inline(1L)).otherwise(DSL.inline(0L)))
                    .`as`(UNPRICED_CALLS),
                sumLong(DSL.`when`(unconvertedCall, DSL.inline(1L)).otherwise(DSL.inline(0L))).`as`(UNCONVERTED_CALLS),
                totalConvertedCost(DSL.condition(DSL.boolOr(unconvertedCall)), convertedCost(callCost, rate)).`as`(COST_MINOR),
            ).from(calls)
            .leftJoin(effective)
            .on(eventId.eq(callEventId))
            .groupBy(groupKey)
            .orderBy(costMicro.desc(), groupKey.asc())
            .fetch { it.toMarginRow() }
    }

    /** Position of a usage event within its request; null when the event has no request ID. */
    private fun requestRowNumber(
        requestId: Field<String?>,
        id: Field<UUID?>,
    ): Field<Int?> =
        DSL
            .`when`(requestId.isNotNull, DSL.rowNumber().over(DSL.partitionBy(requestId).orderBy(id)))
            .`as`(REQ_RN)

    /** Revenue Event totals per request ID; they replace Estimated Revenue for that request. */
    private fun revenueOverrides(tenantId: UUID): Table<*> =
        DSL
            .select(
                REVENUE_EVENT.REQUEST_ID.`as`(REQUEST_ID),
                DSL.sum(REVENUE_EVENT.EST_REVENUE_MINOR).cast(SQLDataType.BIGINT).`as`(OVERRIDE_MINOR),
            ).from(REVENUE_EVENT)
            .where(REVENUE_EVENT.TENANT_ID.eq(tenantId), REVENUE_EVENT.REQUEST_ID.isNotNull)
            .groupBy(REVENUE_EVENT.REQUEST_ID)
            .asTable("r")

    /** The first usage event of a request carries the reported revenue; later ones get zero so it is not double-counted. */
    private fun effectiveRevenue(
        events: Table<*>,
        overrides: Table<*>,
    ): Field<Long?> {
        val override = overrides.long(OVERRIDE_MINOR)
        val position = events.int(REQ_RN)
        return DSL
            .`when`(override.isNotNull.and(position.eq(1)), override)
            .`when`(override.isNotNull.and(position.gt(1)), DSL.inline(0L))
            .otherwise(events.long(EST_REVENUE_MINOR))
    }

    private fun rateInEffectAt(
        tenantId: UUID,
        at: Field<OffsetDateTime?>,
    ): Field<BigDecimal?> {
        val d = DISPLAY_EXCHANGE_RATE
        return DSL.field(
            DSL
                .select(d.MINOR_PER_USD)
                .from(d)
                .where(d.TENANT_ID.eq(tenantId), d.EFFECTIVE_FROM.le(at))
                .orderBy(d.EFFECTIVE_FROM.desc())
                .limit(1),
        )
    }

    /** USD micros x minor units per USD, kept exact (fractions allowed); zero when no rate applies. */
    private fun convertedCost(
        costUsdMicro: Field<Long?>,
        minorPerUsd: Field<BigDecimal?>,
    ): Field<BigDecimal?> =
        DSL
            .`when`(minorPerUsd.isNull, DSL.inline(BigDecimal.ZERO))
            .otherwise(costUsdMicro.cast(SQLDataType.NUMERIC).mul(minorPerUsd).div(MICROS_PER_USD))

    /** Summed exactly and rounded once; empty when any priced call in the group has no rate (ADR-0007). */
    private fun totalConvertedCost(
        anyUnconverted: Condition,
        converted: Field<BigDecimal?>,
    ): Field<BigDecimal?> =
        DSL
            .`when`(anyUnconverted, DSL.castNull(SQLDataType.NUMERIC))
            .otherwise(DSL.round(DSL.sum(converted), 6))

    private fun sumLong(field: Field<Long?>): Field<Long?> = DSL.sum(field).cast(SQLDataType.BIGINT)

    private fun optionalEq(
        column: Field<String?>,
        value: String?,
    ): Condition = if (value == null) DSL.noCondition() else column.eq(value)

    private fun Record.toMarginRow(): MarginRow =
        MarginRow(
            groupKey = requireNotNull(get(GROUP_KEY, String::class.java)),
            requests = get(REQUESTS, Long::class.javaObjectType) ?: 0L,
            llmCalls = get(LLM_CALLS, Long::class.javaObjectType) ?: 0L,
            ratedCredits = LedgerAmount(get(RATED_CREDITS, Long::class.javaObjectType) ?: 0L),
            estRevenueMinor = get(EST_REVENUE_MINOR, Long::class.javaObjectType),
            costUsd = UsdMicros(get(COST_USD_MICRO, Long::class.javaObjectType) ?: 0L),
            unpricedCalls = get(UNPRICED_CALLS, Long::class.javaObjectType) ?: 0L,
            costMinor = get(COST_MINOR, BigDecimal::class.java)?.stripTrailingZeros(),
            unconvertedCalls = get(UNCONVERTED_CALLS, Long::class.javaObjectType) ?: 0L,
        )

    private fun Table<*>.str(name: String): Field<String?> = requireNotNull(field(name, String::class.java))

    private fun Table<*>.long(name: String): Field<Long?> = requireNotNull(field(name, Long::class.javaObjectType))

    private fun Table<*>.int(name: String): Field<Int?> = requireNotNull(field(name, Int::class.javaObjectType))

    private fun Table<*>.decimal(name: String): Field<BigDecimal?> = requireNotNull(field(name, BigDecimal::class.java))

    private fun Table<*>.time(name: String): Field<OffsetDateTime?> = requireNotNull(field(name, OffsetDateTime::class.java))

    private companion object {
        val MICROS_PER_USD: BigDecimal = BigDecimal.valueOf(1_000_000L)

        // Column names of the derived tables built above
        const val GROUP_KEY = "group_key"
        const val FEATURE = "feature"
        const val CUSTOMER_ID = "customer_id"
        const val PLAN_CODE = "plan_code"
        const val TAGS = "tags"
        const val NODE = "node"
        const val REQUEST_ID = "request_id"
        const val PRICE_RULE_TYPE = "price_rule_type"
        const val RATED_CREDITS = "rated_credits"
        const val EST_REVENUE_MINOR = "est_revenue_minor"
        const val TOTAL_COST_USD_MICRO = "total_cost_usd_micro"
        const val COST_USD_MICRO = "cost_usd_micro"
        const val COST_SOURCE = "cost_source"
        const val UNPRICED_CALLS = "unpriced_calls"
        const val UNPRICED_FLAG = "unpriced_flag"
        const val OCCURRED_AT = "occurred_at"
        const val REQ_RN = "req_rn"
        const val OVERRIDE_MINOR = "override_minor"
        const val EFFECTIVE_REVENUE = "effective_revenue_minor"
        const val CALL_COUNT = "call_count"
        const val DISPLAY_RATE = "display_rate"
        const val REQ_CNT = "req_cnt"
        const val LLM_CNT = "llm_cnt"
        const val CREDITS = "credits"
        const val REV_MINOR = "rev_minor"
        const val COST_MICRO = "cost_micro"
        const val UNPRICED_CNT = "unpriced_cnt"
        const val UNCONVERTED_CNT = "unconverted_cnt"
        const val COST_MINOR = "cost_minor"
        const val REQUESTS = "requests"
        const val LLM_CALLS = "llm_calls"
        const val UNCONVERTED_CALLS = "unconverted_calls"
    }
}
