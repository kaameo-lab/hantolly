package com.hantolly.ledger

import org.springframework.jdbc.core.SqlParameterValue
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.ResultSet
import java.sql.Timestamp
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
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
    private val jdbc: JdbcClient,
) {
    fun computeExpiry(ttlSeconds: Long): Instant =
        jdbc
            .sql("SELECT now() + make_interval(secs => :ttl) AS exp")
            .param("ttl", ttlSeconds.toDouble())
            .query(Timestamp::class.java)
            .single()
            .toInstant()

    fun insert(spec: ReservationInsertSpec) {
        jdbc
            .sql(
                """
                INSERT INTO reservation (
                  id, tenant_id, customer_id, feature, idem_key, quantity, price_from, unit_price, amount, status, expires_at,
                  arrears_held, shortfall_limit, arrears_owed_before
                ) VALUES (
                  :id, :tenantId, :customerId, :feature, :idemKey, :quantity, :priceFrom, :unitPrice, :amount, 'HELD', :expiresAt,
                  :arrearsHeld, :shortfallLimit, :owedBefore
                )
                """.trimIndent(),
            ).param("id", spec.id)
            .param("tenantId", spec.tenantId)
            .param("customerId", spec.customerId)
            .param("feature", spec.feature)
            .param("idemKey", spec.idemKey)
            .param("quantity", spec.quantity)
            .param("priceFrom", OffsetDateTime.ofInstant(spec.priceFrom, ZoneOffset.UTC))
            .param("unitPrice", spec.unitPrice)
            .param("amount", spec.amount)
            .param("expiresAt", OffsetDateTime.ofInstant(spec.expiresAt, ZoneOffset.UTC))
            .param("arrearsHeld", spec.arrearsHeld)
            .param("shortfallLimit", SqlParameterValue(Types.BIGINT, spec.shortfallLimit))
            .param("owedBefore", SqlParameterValue(Types.BIGINT, spec.arrearsOwedBefore))
            .update()
    }

    /** Arrears currently held by this customer's open reservations; they count toward the shortfall limit. */
    fun sumHeldArrears(
        tenantId: UUID,
        customerId: String,
        excludeReservationId: UUID? = null,
    ): Long =
        jdbc
            .sql(
                """
                SELECT COALESCE(SUM(arrears_held), 0)
                  FROM reservation
                 WHERE tenant_id = :tenantId AND customer_id = :customerId AND status = 'HELD'
                   AND (CAST(:excludeId AS uuid) IS NULL OR id <> :excludeId)
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .param("excludeId", SqlParameterValue(Types.OTHER, excludeReservationId))
            .query(Long::class.java)
            .single()

    fun findCustomerId(
        tenantId: UUID,
        reservationId: UUID,
    ): String? =
        jdbc
            .sql("SELECT customer_id FROM reservation WHERE id = :id AND tenant_id = :tenantId")
            .param("id", reservationId)
            .param("tenantId", tenantId)
            .query(String::class.java)
            .optional()
            .orElse(null)

    fun lockForUpdate(
        tenantId: UUID,
        reservationId: UUID,
    ): ReservationRow =
        jdbc
            .sql(
                """
                SELECT id, tenant_id, customer_id, feature, quantity, unit_price, amount, status,
                       arrears_held, shortfall_limit, arrears_owed_before
                  FROM reservation
                 WHERE id = :id AND tenant_id = :tenantId
                 FOR UPDATE
                """.trimIndent(),
            ).param("id", reservationId)
            .param("tenantId", tenantId)
            .query { rs, _ -> mapReservation(rs) }
            .single()

    fun lockByOriginKey(
        tenantId: UUID,
        customerId: String,
        originKey: String,
    ): ReservationRow? =
        jdbc
            .sql(
                """
                SELECT id, tenant_id, customer_id, feature, quantity, unit_price, amount, status,
                       arrears_held, shortfall_limit, arrears_owed_before
                  FROM reservation
                 WHERE tenant_id = :tenantId AND customer_id = :customerId AND idem_key = :originKey
                 FOR UPDATE
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .param("originKey", originKey)
            .query { rs, _ -> mapReservation(rs) }
            .optional()
            .orElse(null)

    fun findLotHolds(reservationId: UUID): List<LotHoldRow> =
        jdbc
            .sql(
                """
                SELECT lot_id, hold_order, amount
                  FROM lot_hold
                 WHERE reservation_id = :resId
                 ORDER BY hold_order ASC
                """.trimIndent(),
            ).param("resId", reservationId)
            .query { rs, _ ->
                LotHoldRow(
                    lotId = rs.getObject("lot_id", UUID::class.java),
                    holdOrder = rs.getInt("hold_order"),
                    amount = rs.getLong("amount"),
                )
            }.list()

    fun insertLotHold(
        reservationId: UUID,
        lotId: UUID,
        holdOrder: Int,
        amount: Long,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO lot_hold (reservation_id, lot_id, hold_order, amount)
                VALUES (:resId, :lotId, :holdOrder, :amount)
                """.trimIndent(),
            ).param("resId", reservationId)
            .param("lotId", lotId)
            .param("holdOrder", holdOrder)
            .param("amount", amount)
            .update()
    }

    fun markFinalized(
        reservationId: UUID,
        status: ReservationStatus,
        committedAmount: Long,
        requestId: String? = null,
    ) {
        jdbc
            .sql(
                """
                UPDATE reservation
                   SET status = :status, committed = :committed, request_id = :reqId
                 WHERE id = :id
                """.trimIndent(),
            ).param("status", status.name)
            .param("committed", committedAmount)
            .param("reqId", requestId)
            .param("id", reservationId)
            .update()
    }

    private fun mapReservation(rs: ResultSet): ReservationRow =
        ReservationRow(
            id = rs.getObject("id", UUID::class.java),
            tenantId = rs.getObject("tenant_id", UUID::class.java),
            customerId = rs.getString("customer_id"),
            feature = rs.getString("feature"),
            quantity = rs.getLong("quantity"),
            unitPrice = rs.getLong("unit_price"),
            amount = rs.getLong("amount"),
            status = ReservationStatus.valueOf(rs.getString("status")),
            arrearsHeld = rs.getLong("arrears_held"),
            shortfallLimit = (rs.getObject("shortfall_limit") as? Number)?.toLong(),
            arrearsOwedBefore = (rs.getObject("arrears_owed_before") as? Number)?.toLong(),
        )
}
