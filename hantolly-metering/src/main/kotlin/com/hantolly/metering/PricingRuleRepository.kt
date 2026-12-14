package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import com.hantolly.schema.jooq.tables.records.PriceBookRecord
import com.hantolly.schema.jooq.tables.references.PRICE_BOOK
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.impl.DSL
import java.time.Instant
import java.util.UUID

class PricingRuleRepository(
    private val dsl: DSLContext,
) {
    fun upsert(
        tenantId: UUID,
        rule: PricingRuleVersion,
    ): PricingRuleVersion {
        val config =
            if (rule.ruleType == PricingRuleType.MODEL_TOKEN_RATES) {
                MeteringJson.toJson(RuleConfigPayload(rates = rule.tokenRates.toSortedMap()))
            } else {
                "{}"
            }

        dsl
            .insertInto(PRICE_BOOK)
            .set(PRICE_BOOK.TENANT_ID, tenantId)
            .set(PRICE_BOOK.FEATURE, rule.feature)
            .set(PRICE_BOOK.CREDITS_PER_UNIT, rule.creditsOrUnitPrice.micros)
            .set(PRICE_BOOK.EFFECTIVE_FROM, rule.effectiveFrom.toUtc())
            .set(PRICE_BOOK.RULE_TYPE, rule.ruleType.name)
            .set(PRICE_BOOK.RULE_CONFIG, JSONB.valueOf(config))
            .onConflict(PRICE_BOOK.TENANT_ID, PRICE_BOOK.FEATURE, PRICE_BOOK.EFFECTIVE_FROM)
            .doUpdate()
            .set(PRICE_BOOK.CREDITS_PER_UNIT, DSL.excluded(PRICE_BOOK.CREDITS_PER_UNIT))
            .set(PRICE_BOOK.RULE_TYPE, DSL.excluded(PRICE_BOOK.RULE_TYPE))
            .set(PRICE_BOOK.RULE_CONFIG, DSL.excluded(PRICE_BOOK.RULE_CONFIG))
            .execute()

        return rule
    }

    /** The version in effect at [at], or at the database's current time when [at] is null. */
    fun findEffective(
        tenantId: UUID,
        feature: String,
        at: Instant? = null,
    ): PricingRuleVersion {
        val effectiveAt = at?.let { DSL.value(it.toUtc()) } ?: DSL.currentOffsetDateTime()
        return dsl
            .selectFrom(PRICE_BOOK)
            .where(PRICE_BOOK.TENANT_ID.eq(tenantId), PRICE_BOOK.FEATURE.eq(feature), PRICE_BOOK.EFFECTIVE_FROM.le(effectiveAt))
            .orderBy(PRICE_BOOK.EFFECTIVE_FROM.desc())
            .limit(1)
            .fetchOne()
            ?.toDomain()
            ?: throw PriceNotFoundException(feature)
    }

    fun findExactVersion(
        tenantId: UUID,
        feature: String,
        effectiveFrom: Instant,
    ): PricingRuleVersion =
        dsl
            .selectFrom(PRICE_BOOK)
            .where(
                PRICE_BOOK.TENANT_ID.eq(tenantId),
                PRICE_BOOK.FEATURE.eq(feature),
                PRICE_BOOK.EFFECTIVE_FROM.eq(effectiveFrom.toUtc()),
            ).fetchOne()
            ?.toDomain()
            ?: throw PriceNotFoundException(feature)

    private fun PriceBookRecord.toDomain(): PricingRuleVersion {
        val type = PricingRuleType.valueOf(requireNotNull(ruleType))
        val rates =
            if (type == PricingRuleType.MODEL_TOKEN_RATES) {
                MeteringJson.fromJson<RuleConfigPayload>(requireNotNull(ruleConfig).data()).rates
            } else {
                emptyMap()
            }
        return PricingRuleVersion(
            feature = feature,
            ruleType = type,
            creditsOrUnitPrice = LedgerAmount(creditsPerUnit),
            tokenRates = rates,
            effectiveFrom = effectiveFrom.toInstant(),
        )
    }

    private data class RuleConfigPayload(
        val rates: Map<String, TokenCreditRate> = emptyMap(),
    )
}
