package com.hantolly.ledger

import com.hantolly.core.LedgerAmount
import com.hantolly.core.UuidV7
import com.hantolly.schema.jooq.tables.references.ARREARS_ITEM
import com.hantolly.schema.jooq.tables.references.LEDGER_LOT
import com.hantolly.schema.jooq.tables.references.LOT_CONSUMPTION
import com.hantolly.schema.jooq.tables.references.UNCOLLECTED_USAGE
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.jooq.types.YearToMonth
import java.time.Instant
import java.util.UUID

internal data class LotInsertSpec(
    val tenantId: UUID,
    val customerId: String,
    val grantedMicros: Long,
    val paidMinor: Long,
    val expiresAt: Instant?,
    val sourceType: LotSourceType,
    val sourceRef: String?,
)

internal data class ActiveLotRow(
    val id: UUID,
    val granted: Long,
    val available: Long,
    val consumed: Long,
    val paidMinor: Long,
    val recognizedMinor: Long,
)

internal data class LockedLotRow(
    val id: UUID,
    val granted: Long,
    val consumed: Long,
    val paidMinor: Long,
    val recognizedMinor: Long,
    val isExpiredNow: Boolean,
)

internal data class RefundLotRow(
    val id: UUID,
    val available: Long,
    val expired: Long,
    val paidMinor: Long,
    val recognizedMinor: Long,
    val refundedMinor: Long,
    val refundWindowClosed: Boolean,
)

internal data class ArrearsRow(
    val id: Long,
    val txnId: UUID,
    val feature: String,
    val amount: Long,
    val settled: Long,
    val occurredAt: Instant,
)

internal data class LotConsumptionInsert(
    val txnId: UUID,
    val lotId: UUID,
    val feature: String,
    val amount: Long,
    val revenueMinor: Long,
    val occurredAt: Instant? = null,
)

internal class LedgerLotRepository(
    private val dsl: DSLContext,
) {
    private val l = LEDGER_LOT
    private val arrears = ARREARS_ITEM

    fun insertLot(spec: LotInsertSpec): UUID {
        val lotId = UuidV7.generate()
        dsl
            .insertInto(l)
            .set(l.ID, lotId)
            .set(l.TENANT_ID, spec.tenantId)
            .set(l.CUSTOMER_ID, spec.customerId)
            .set(l.GRANTED, spec.grantedMicros)
            .set(l.AVAILABLE, spec.grantedMicros)
            .set(l.PAID_MINOR, spec.paidMinor)
            .set(l.EXPIRES_AT, spec.expiresAt?.toUtc())
            .set(l.SOURCE_TYPE, spec.sourceType.name)
            .set(l.SOURCE_REF, spec.sourceRef)
            .execute()
        return lotId
    }

    fun lockActiveLotsFifo(
        tenantId: UUID,
        customerId: String,
    ): List<ActiveLotRow> =
        dsl
            .select(l.ID, l.GRANTED, l.AVAILABLE, l.CONSUMED, l.PAID_MINOR, l.RECOGNIZED_MINOR)
            .from(l)
            .where(
                l.TENANT_ID.eq(tenantId),
                l.CUSTOMER_ID.eq(customerId),
                l.AVAILABLE.gt(0L),
                l.EXPIRES_AT.isNull.or(l.EXPIRES_AT.gt(dbNow())),
            ).orderBy(l.EXPIRES_AT.asc().nullsLast(), l.ID.asc())
            .forUpdate()
            .fetch {
                ActiveLotRow(
                    id = it.req(l.ID),
                    granted = it.req(l.GRANTED),
                    available = it.req(l.AVAILABLE),
                    consumed = it.req(l.CONSUMED),
                    paidMinor = it.req(l.PAID_MINOR),
                    recognizedMinor = it.req(l.RECOGNIZED_MINOR),
                )
            }

    fun lockLotsById(lotIds: List<UUID>): Map<UUID, LockedLotRow> {
        if (lotIds.isEmpty()) return emptyMap()
        val isExpiredNow = DSL.field(l.EXPIRES_AT.isNotNull.and(l.EXPIRES_AT.le(dbNow()))).`as`("is_expired_now")
        return dsl
            .select(l.ID, l.GRANTED, l.CONSUMED, l.PAID_MINOR, l.RECOGNIZED_MINOR, isExpiredNow)
            .from(l)
            .where(l.ID.`in`(lotIds.distinct()))
            .orderBy(l.ID.asc())
            .forUpdate()
            .fetch {
                LockedLotRow(
                    id = it.req(l.ID),
                    granted = it.req(l.GRANTED),
                    consumed = it.req(l.CONSUMED),
                    paidMinor = it.req(l.PAID_MINOR),
                    recognizedMinor = it.req(l.RECOGNIZED_MINOR),
                    isExpiredNow = it.req(isExpiredNow),
                )
            }.associateBy { it.id }
    }

    fun lockOverdueLots(
        tenantId: UUID,
        customerId: String,
    ): List<Pair<UUID, Long>> =
        dsl
            .select(l.ID, l.AVAILABLE)
            .from(l)
            .where(
                l.TENANT_ID.eq(tenantId),
                l.CUSTOMER_ID.eq(customerId),
                l.AVAILABLE.gt(0L),
                l.EXPIRES_AT.le(dbNow()),
            ).orderBy(l.ID.asc())
            .forUpdate()
            .fetch { it.req(l.ID) to it.req(l.AVAILABLE) }

    fun markLotExpired(lotId: UUID) {
        dsl
            .update(l)
            .set(l.EXPIRED, l.EXPIRED.plus(l.AVAILABLE))
            .set(l.AVAILABLE, 0L)
            .where(l.ID.eq(lotId))
            .execute()
    }

    fun holdFromLot(
        lotId: UUID,
        amount: Long,
    ) = move(lotId, amount, from = l.AVAILABLE, to = l.HELD)

    fun releaseHeldToAvailable(
        lotId: UUID,
        amount: Long,
    ) = move(lotId, amount, from = l.HELD, to = l.AVAILABLE)

    fun releaseHeldToExpired(
        lotId: UUID,
        amount: Long,
    ) = move(lotId, amount, from = l.HELD, to = l.EXPIRED)

    fun deductAvailableAsRefunded(
        lotId: UUID,
        amount: Long,
    ) = move(lotId, amount, from = l.AVAILABLE, to = l.REFUNDED)

    fun consumeFromHeld(
        lotId: UUID,
        used: Long,
        newConsumed: Long,
        newRecognized: Long,
    ) = consume(lotId, l.HELD, used, newConsumed, newRecognized)

    fun consumeFromAvailable(
        lotId: UUID,
        taken: Long,
        newConsumed: Long,
        newRecognized: Long,
    ) = consume(lotId, l.AVAILABLE, taken, newConsumed, newRecognized)

    fun updateAfterSettlement(
        lotId: UUID,
        available: Long,
        consumed: Long,
        recognized: Long,
    ) {
        dsl
            .update(l)
            .set(l.AVAILABLE, available)
            .set(l.CONSUMED, consumed)
            .set(l.RECOGNIZED_MINOR, recognized)
            .where(l.ID.eq(lotId))
            .execute()
    }

    fun insertConsumption(record: LotConsumptionInsert) {
        val c = LOT_CONSUMPTION
        dsl
            .insertInto(c)
            .set(c.TXN_ID, record.txnId)
            .set(c.LOT_ID, record.lotId)
            .set(c.FEATURE, record.feature)
            .set(c.AMOUNT, record.amount)
            .set(c.REVENUE_MINOR, record.revenueMinor)
            .set(c.OCCURRED_AT, c.OCCURRED_AT.valueOrDbNow(record.occurredAt))
            .execute()
    }

    fun insertArrearsItem(
        txnId: UUID,
        tenantId: UUID,
        customerId: String,
        feature: String,
        amount: Long,
        reason: ArrearsReason,
        occurredAt: Instant? = null,
        shortfallLimit: Long? = null,
        owedBefore: Long? = null,
    ) {
        dsl
            .insertInto(arrears)
            .set(arrears.TXN_ID, txnId)
            .set(arrears.TENANT_ID, tenantId)
            .set(arrears.CUSTOMER_ID, customerId)
            .set(arrears.FEATURE, feature)
            .set(arrears.AMOUNT, amount)
            .set(arrears.SETTLED, 0L)
            .set(arrears.OCCURRED_AT, arrears.OCCURRED_AT.valueOrDbNow(occurredAt))
            .set(arrears.REASON, reason.name)
            .set(arrears.SHORTFALL_LIMIT, shortfallLimit)
            .set(arrears.OWED_BEFORE, owedBefore)
            .execute()
    }

    fun lockUnsettledArrears(
        tenantId: UUID,
        customerId: String,
    ): List<ArrearsRow> =
        dsl
            .select(arrears.ID, arrears.TXN_ID, arrears.FEATURE, arrears.AMOUNT, arrears.SETTLED, arrears.OCCURRED_AT)
            .from(arrears)
            .where(arrears.TENANT_ID.eq(tenantId), arrears.CUSTOMER_ID.eq(customerId), arrears.SETTLED.lt(arrears.AMOUNT))
            .orderBy(arrears.TXN_ID.asc(), arrears.ID.asc())
            .forUpdate()
            .fetch {
                ArrearsRow(
                    id = it.req(arrears.ID),
                    txnId = it.req(arrears.TXN_ID),
                    feature = it.req(arrears.FEATURE),
                    amount = it.req(arrears.AMOUNT),
                    settled = it.req(arrears.SETTLED),
                    occurredAt = it.req(arrears.OCCURRED_AT).toInstant(),
                )
            }

    fun incrementArrearsSettled(
        itemId: Long,
        paid: Long,
    ) {
        dsl
            .update(arrears)
            .set(arrears.SETTLED, arrears.SETTLED.plus(paid))
            .where(arrears.ID.eq(itemId))
            .execute()
    }

    /** Outstanding Arrears that count toward the shortfall limit (everything except outage Arrears). */
    fun sumOutstandingNonOutageArrears(
        tenantId: UUID,
        customerId: String,
    ): Long = sumOpenArrears(tenantId, customerId, arrears.REASON.ne(ArrearsReason.OUTAGE.name))

    /** Open (unsettled) Arrears items, which a manual settlement can pay. */
    fun sumOpenArrears(
        tenantId: UUID,
        customerId: String,
    ): Long = sumOpenArrears(tenantId, customerId, DSL.noCondition())

    private fun sumOpenArrears(
        tenantId: UUID,
        customerId: String,
        reasonFilter: Condition,
    ): Long =
        dsl.sumOrZero(
            arrears.AMOUNT.minus(arrears.SETTLED),
            arrears,
            arrears.TENANT_ID.eq(tenantId),
            arrears.CUSTOMER_ID.eq(customerId),
            arrears.SETTLED.lt(arrears.AMOUNT),
            reasonFilter,
        )

    fun postpaidLotExists(
        tenantId: UUID,
        paymentRef: String,
    ): Boolean =
        dsl.fetchExists(
            l,
            l.TENANT_ID.eq(tenantId),
            l.SOURCE_TYPE.eq(LotSourceType.POSTPAID.name),
            l.SOURCE_REF.eq(paymentRef),
        )

    fun insertUncollected(
        tenantId: UUID,
        customerId: String,
        feature: String,
        txnId: UUID?,
        reservationId: UUID?,
        amount: Long,
        occurredAt: Instant?,
    ) {
        val u = UNCOLLECTED_USAGE
        dsl
            .insertInto(u)
            .set(u.TENANT_ID, tenantId)
            .set(u.CUSTOMER_ID, customerId)
            .set(u.FEATURE, feature)
            .set(u.TXN_ID, txnId)
            .set(u.RESERVATION_ID, reservationId)
            .set(u.AMOUNT, amount)
            .set(u.OCCURRED_AT, u.OCCURRED_AT.valueOrDbNow(occurredAt))
            .execute()
    }

    fun findCustomerId(
        tenantId: UUID,
        lotId: UUID,
    ): String? =
        dsl
            .select(l.CUSTOMER_ID)
            .from(l)
            .where(l.ID.eq(lotId), l.TENANT_ID.eq(tenantId))
            .fetchOne(l.CUSTOMER_ID)

    fun lockForRefund(
        tenantId: UUID,
        lotId: UUID,
    ): RefundLotRow {
        val refundWindowClosed =
            DSL
                .field(l.EXPIRES_AT.isNotNull.and(l.EXPIRES_AT.plus(REFUND_WINDOW).lt(dbNow())))
                .`as`("refund_window_closed")
        return dsl
            .select(l.ID, l.AVAILABLE, l.EXPIRED, l.PAID_MINOR, l.RECOGNIZED_MINOR, l.REFUNDED_MINOR, refundWindowClosed)
            .from(l)
            .where(l.ID.eq(lotId), l.TENANT_ID.eq(tenantId))
            .forUpdate()
            .fetchSingle {
                RefundLotRow(
                    id = it.req(l.ID),
                    available = it.req(l.AVAILABLE),
                    expired = it.req(l.EXPIRED),
                    paidMinor = it.req(l.PAID_MINOR),
                    recognizedMinor = it.req(l.RECOGNIZED_MINOR),
                    refundedMinor = it.req(l.REFUNDED_MINOR),
                    refundWindowClosed = it.req(refundWindowClosed),
                )
            }
    }

    fun applyAvailableRefund(
        lotId: UUID,
        amount: Long,
        refundedMinor: Long,
    ) = applyRefund(lotId, l.AVAILABLE, amount, refundedMinor)

    fun applyExpiredRefund(
        lotId: UUID,
        amount: Long,
        refundedMinor: Long,
    ) = applyRefund(lotId, l.EXPIRED, amount, refundedMinor)

    fun findActiveOrHeldLots(
        tenantId: UUID,
        customerId: String,
    ): List<LedgerLot> =
        dsl
            .selectFrom(l)
            .where(
                l.TENANT_ID.eq(tenantId),
                l.CUSTOMER_ID.eq(customerId),
                l.AVAILABLE.gt(0L).or(l.HELD.gt(0L)),
            ).orderBy(l.EXPIRES_AT.asc().nullsLast(), l.ID.asc())
            .fetch {
                LedgerLot(
                    id = it.req(l.ID),
                    tenantId = it.req(l.TENANT_ID),
                    customerId = it.req(l.CUSTOMER_ID),
                    granted = LedgerAmount(it.req(l.GRANTED)),
                    available = LedgerAmount(it.req(l.AVAILABLE)),
                    held = LedgerAmount(it.req(l.HELD)),
                    consumed = LedgerAmount(it.req(l.CONSUMED)),
                    expired = LedgerAmount(it.req(l.EXPIRED)),
                    refunded = LedgerAmount(it.req(l.REFUNDED)),
                    paidMinor = it.req(l.PAID_MINOR),
                    recognizedMinor = it.req(l.RECOGNIZED_MINOR),
                    refundedMinor = it.req(l.REFUNDED_MINOR),
                    expiresAt = it.get(l.EXPIRES_AT)?.toInstant(),
                    sourceType = LotSourceType.valueOf(it.req(l.SOURCE_TYPE)),
                    sourceRef = it.get(l.SOURCE_REF),
                )
            }

    /** Moves [amount] between two balance columns of one lot (`from -= amount, to += amount`). */
    private fun move(
        lotId: UUID,
        amount: Long,
        from: Field<Long?>,
        to: Field<Long?>,
    ) {
        dsl
            .update(l)
            .set(from, from.minus(amount))
            .set(to, to.plus(amount))
            .where(l.ID.eq(lotId))
            .execute()
    }

    private fun consume(
        lotId: UUID,
        from: Field<Long?>,
        amount: Long,
        newConsumed: Long,
        newRecognized: Long,
    ) {
        dsl
            .update(l)
            .set(from, from.minus(amount))
            .set(l.CONSUMED, newConsumed)
            .set(l.RECOGNIZED_MINOR, newRecognized)
            .where(l.ID.eq(lotId))
            .execute()
    }

    private fun applyRefund(
        lotId: UUID,
        from: Field<Long?>,
        amount: Long,
        refundedMinor: Long,
    ) {
        dsl
            .update(l)
            .set(from, from.minus(amount))
            .set(l.REFUNDED, l.REFUNDED.plus(amount))
            .set(l.REFUNDED_MINOR, l.REFUNDED_MINOR.plus(refundedMinor))
            .where(l.ID.eq(lotId))
            .execute()
    }

    companion object {
        /** A lot stays refundable for five years after it expires. */
        private val REFUND_WINDOW = YearToMonth(5)
    }
}
