package com.hantolly.ledger

import com.hantolly.schema.jooq.tables.references.LOT_HOLD
import com.hantolly.schema.jooq.tables.references.RESERVATION
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import org.jooq.types.DayToSecond
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal data class ReservationRow(
    val id: UUID,
    val tenantId: UUID,
    val customerId: String,
    val feature: String,
    val quantity: Long,
    val unitPrice: Long,
    val amount: Long,
    val status: ReservationStatus,
    /** Part of [amount] held from Arrears (within the shortfall limit) rather than from lots. */
    val arrearsHeld: Long = 0L,
    val shortfallLimit: Long? = null,
    val arrearsOwedBefore: Long? = null,
) {
    val lotHeld: Long get() = amount - arrearsHeld
}

internal data class LotHoldRow(
    val lotId: UUID,
    val holdOrder: Int,
    val amount: Long,
)

internal data class ReservationInsertSpec(
    val id: UUID,
    val tenantId: UUID,
    val customerId: String,
    val feature: String,
    val idemKey: String,
    val quantity: Long,
    val priceFrom: Instant,
    val unitPrice: Long,
    val amount: Long,
    val expiresAt: Instant,
    val arrearsHeld: Long = 0L,
    val shortfallLimit: Long? = null,
    val arrearsOwedBefore: Long? = null,
)

internal class ReservationRepository(
    private val dsl: DSLContext,
) {
    private val r = RESERVATION

    fun computeExpiry(ttlSeconds: Long): Instant =
        requireNotNull(
            dsl
                .select(dbNow().plus(DayToSecond.valueOf(Duration.ofSeconds(ttlSeconds))))
                .fetchSingle()
                .value1(),
        ).toInstant()

    fun insert(spec: ReservationInsertSpec) {
        dsl
            .insertInto(r)
            .set(r.ID, spec.id)
            .set(r.TENANT_ID, spec.tenantId)
            .set(r.CUSTOMER_ID, spec.customerId)
            .set(r.FEATURE, spec.feature)
            .set(r.IDEM_KEY, spec.idemKey)
            .set(r.QUANTITY, spec.quantity)
            .set(r.PRICE_FROM, spec.priceFrom.toUtc())
            .set(r.UNIT_PRICE, spec.unitPrice)
            .set(r.AMOUNT, spec.amount)
            .set(r.STATUS, ReservationStatus.HELD.name)
            .set(r.EXPIRES_AT, spec.expiresAt.toUtc())
            .set(r.ARREARS_HELD, spec.arrearsHeld)
            .set(r.SHORTFALL_LIMIT, spec.shortfallLimit)
            .set(r.ARREARS_OWED_BEFORE, spec.arrearsOwedBefore)
            .execute()
    }

    /** Arrears currently held by this customer's open reservations; they count toward the shortfall limit. */
    fun sumHeldArrears(
        tenantId: UUID,
        customerId: String,
        excludeReservationId: UUID? = null,
    ): Long =
        dsl
            .select(DSL.coalesce(DSL.sum(r.ARREARS_HELD), BigDecimal.ZERO))
            .from(r)
            .where(
                r.TENANT_ID.eq(tenantId),
                r.CUSTOMER_ID.eq(customerId),
                r.STATUS.eq(ReservationStatus.HELD.name),
                excludeReservationId?.let { r.ID.ne(it) } ?: DSL.noCondition(),
            ).fetchSingle()
            .value1()
            .longValueExact()

    fun findCustomerId(
        tenantId: UUID,
        reservationId: UUID,
    ): String? =
        dsl
            .select(r.CUSTOMER_ID)
            .from(r)
            .where(r.ID.eq(reservationId), r.TENANT_ID.eq(tenantId))
            .fetchOne(r.CUSTOMER_ID)

    fun lockForUpdate(
        tenantId: UUID,
        reservationId: UUID,
    ): ReservationRow = lockWhere(r.ID.eq(reservationId), r.TENANT_ID.eq(tenantId)).fetchSingle(::mapReservation)

    fun lockByOriginKey(
        tenantId: UUID,
        customerId: String,
        originKey: String,
    ): ReservationRow? =
        lockWhere(r.TENANT_ID.eq(tenantId), r.CUSTOMER_ID.eq(customerId), r.IDEM_KEY.eq(originKey))
            .fetchOne(::mapReservation)

    fun findLotHolds(reservationId: UUID): List<LotHoldRow> =
        dsl
            .select(LOT_HOLD.LOT_ID, LOT_HOLD.HOLD_ORDER, LOT_HOLD.AMOUNT)
            .from(LOT_HOLD)
            .where(LOT_HOLD.RESERVATION_ID.eq(reservationId))
            .orderBy(LOT_HOLD.HOLD_ORDER.asc())
            .fetch {
                LotHoldRow(
                    lotId = it.req(LOT_HOLD.LOT_ID),
                    holdOrder = it.req(LOT_HOLD.HOLD_ORDER),
                    amount = it.req(LOT_HOLD.AMOUNT),
                )
            }

    fun insertLotHold(
        reservationId: UUID,
        lotId: UUID,
        holdOrder: Int,
        amount: Long,
    ) {
        dsl
            .insertInto(LOT_HOLD)
            .set(LOT_HOLD.RESERVATION_ID, reservationId)
            .set(LOT_HOLD.LOT_ID, lotId)
            .set(LOT_HOLD.HOLD_ORDER, holdOrder)
            .set(LOT_HOLD.AMOUNT, amount)
            .execute()
    }

    fun markFinalized(
        reservationId: UUID,
        status: ReservationStatus,
        committedAmount: Long,
        requestId: String? = null,
    ) {
        dsl
            .update(r)
            .set(r.STATUS, status.name)
            .set(r.COMMITTED, committedAmount)
            .set(r.REQUEST_ID, requestId)
            .where(r.ID.eq(reservationId))
            .execute()
    }

    private fun lockWhere(vararg conditions: Condition) =
        dsl
            .select(
                r.ID,
                r.TENANT_ID,
                r.CUSTOMER_ID,
                r.FEATURE,
                r.QUANTITY,
                r.UNIT_PRICE,
                r.AMOUNT,
                r.STATUS,
                r.ARREARS_HELD,
                r.SHORTFALL_LIMIT,
                r.ARREARS_OWED_BEFORE,
            ).from(r)
            .where(*conditions)
            .forUpdate()

    private fun mapReservation(rec: Record): ReservationRow =
        ReservationRow(
            id = rec.req(r.ID),
            tenantId = rec.req(r.TENANT_ID),
            customerId = rec.req(r.CUSTOMER_ID),
            feature = rec.req(r.FEATURE),
            quantity = rec.req(r.QUANTITY),
            unitPrice = rec.req(r.UNIT_PRICE),
            amount = rec.req(r.AMOUNT),
            status = ReservationStatus.valueOf(rec.req(r.STATUS)),
            arrearsHeld = rec.req(r.ARREARS_HELD),
            shortfallLimit = rec.get(r.SHORTFALL_LIMIT),
            arrearsOwedBefore = rec.get(r.ARREARS_OWED_BEFORE),
        )
}
