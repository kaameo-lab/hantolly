package com.hantolly.metering

import com.hantolly.schema.jooq.tables.records.ModelPriceBookRecord
import com.hantolly.schema.jooq.tables.references.MODEL_PRICE_BOOK
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.time.Instant
import java.util.UUID

class ModelPriceBookRepository(
    private val dsl: DSLContext,
) {
    fun upsert(
        tenantId: UUID,
        price: ModelPriceVersion,
    ): ModelPriceVersion {
        val m = MODEL_PRICE_BOOK
        dsl
            .insertInto(m)
            .set(m.TENANT_ID, tenantId)
            .set(m.MODEL, price.model)
            .set(m.INPUT_USD_MICRO_PER_1M, price.inputUsdPer1m.micros)
            .set(m.OUTPUT_USD_MICRO_PER_1M, price.outputUsdPer1m.micros)
            .set(m.CACHE_READ_USD_MICRO_PER_1M, price.cacheReadUsdPer1m.micros)
            .set(m.CACHE_WRITE_USD_MICRO_PER_1M, price.cacheWriteUsdPer1m.micros)
            .set(m.EFFECTIVE_FROM, price.effectiveFrom.toUtc())
            .onConflict(m.TENANT_ID, m.MODEL, m.EFFECTIVE_FROM)
            .doUpdate()
            .set(m.INPUT_USD_MICRO_PER_1M, DSL.excluded(m.INPUT_USD_MICRO_PER_1M))
            .set(m.OUTPUT_USD_MICRO_PER_1M, DSL.excluded(m.OUTPUT_USD_MICRO_PER_1M))
            .set(m.CACHE_READ_USD_MICRO_PER_1M, DSL.excluded(m.CACHE_READ_USD_MICRO_PER_1M))
            .set(m.CACHE_WRITE_USD_MICRO_PER_1M, DSL.excluded(m.CACHE_WRITE_USD_MICRO_PER_1M))
            .execute()

        return price
    }

    fun findEffectiveOrNull(
        tenantId: UUID,
        model: String,
        at: Instant,
    ): ModelPriceVersion? =
        dsl
            .selectFrom(MODEL_PRICE_BOOK)
            .where(
                MODEL_PRICE_BOOK.TENANT_ID.eq(tenantId),
                MODEL_PRICE_BOOK.MODEL.eq(model),
                MODEL_PRICE_BOOK.EFFECTIVE_FROM.le(at.toUtc()),
            ).orderBy(MODEL_PRICE_BOOK.EFFECTIVE_FROM.desc())
            .limit(1)
            .fetchOne()
            ?.toDomain()

    fun findExactVersionOrNull(
        tenantId: UUID,
        model: String,
        effectiveFrom: Instant,
    ): ModelPriceVersion? =
        dsl
            .selectFrom(MODEL_PRICE_BOOK)
            .where(
                MODEL_PRICE_BOOK.TENANT_ID.eq(tenantId),
                MODEL_PRICE_BOOK.MODEL.eq(model),
                MODEL_PRICE_BOOK.EFFECTIVE_FROM.eq(effectiveFrom.toUtc()),
            ).fetchOne()
            ?.toDomain()

    private fun ModelPriceBookRecord.toDomain(): ModelPriceVersion =
        ModelPriceVersion(
            model = model,
            inputUsdPer1m = UsdMicros(inputUsdMicroPer_1m),
            outputUsdPer1m = UsdMicros(outputUsdMicroPer_1m),
            cacheReadUsdPer1m = UsdMicros(requireNotNull(cacheReadUsdMicroPer_1m)),
            cacheWriteUsdPer1m = UsdMicros(requireNotNull(cacheWriteUsdMicroPer_1m)),
            effectiveFrom = effectiveFrom.toInstant(),
        )
}
