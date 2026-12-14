package com.hantolly.ledger

import com.hantolly.core.LedgerAmount
import com.hantolly.core.UuidV7
import org.springframework.jdbc.core.SqlParameterValue
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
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
    private val jdbc: JdbcClient,
) {
    fun insertLot(spec: LotInsertSpec): UUID {
        val lotId = UuidV7.generate()
        jdbc
            .sql(
                """
                INSERT INTO ledger_lot (
                  id, tenant_id, customer_id, granted, available, paid_minor, expires_at, source_type, source_ref
                ) VALUES (
                  :id, :tenantId, :customerId, :granted, :available, :paidMinor, :expiresAt, :sourceType, :sourceRef
                )
                """.trimIndent(),
            ).param("id", lotId)
            .param("tenantId", spec.tenantId)
            .param("customerId", spec.customerId)
            .param("granted", spec.grantedMicros)
            .param("available", spec.grantedMicros)
            .param("paidMinor", spec.paidMinor)
            .param("expiresAt", spec.expiresAt?.let { OffsetDateTime.ofInstant(it, ZoneOffset.UTC) })
            .param("sourceType", spec.sourceType.name)
            .param("sourceRef", spec.sourceRef)
            .update()
        return lotId
    }

    fun lockActiveLotsFifo(
        tenantId: UUID,
        customerId: String,
    ): List<ActiveLotRow> =
        jdbc
            .sql(
                """
                SELECT id, granted, available, consumed, paid_minor, recognized_minor
                  FROM ledger_lot
                 WHERE tenant_id = :tenantId
                   AND customer_id = :customerId
                   AND available > 0
                   AND (expires_at IS NULL OR expires_at > now())
                 ORDER BY expires_at NULLS LAST, id ASC
                 FOR UPDATE
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .query { rs, _ ->
                ActiveLotRow(
                    id = rs.getObject("id", UUID::class.java),
                    granted = rs.getLong("granted"),
                    available = rs.getLong("available"),
                    consumed = rs.getLong("consumed"),
                    paidMinor = rs.getLong("paid_minor"),
                    recognizedMinor = rs.getLong("recognized_minor"),
                )
            }.list()

    fun lockLotsById(lotIds: List<UUID>): Map<UUID, LockedLotRow> {
        if (lotIds.isEmpty()) return emptyMap()
        return jdbc
            .sql(
                """
                SELECT id, granted, consumed, paid_minor, recognized_minor,
                       (expires_at IS NOT NULL AND expires_at <= now()) AS is_expired_now
                  FROM ledger_lot
                 WHERE id IN (:ids)
                 ORDER BY id ASC
                 FOR UPDATE
                """.trimIndent(),
            ).param("ids", lotIds.distinct())
            .query { rs, _ ->
                LockedLotRow(
                    id = rs.getObject("id", UUID::class.java),
                    granted = rs.getLong("granted"),
                    consumed = rs.getLong("consumed"),
                    paidMinor = rs.getLong("paid_minor"),
                    recognizedMinor = rs.getLong("recognized_minor"),
                    isExpiredNow = rs.getBoolean("is_expired_now"),
                )
            }.list()
            .associateBy { it.id }
    }

    fun lockOverdueLots(
        tenantId: UUID,
        customerId: String,
    ): List<Pair<UUID, Long>> =
        jdbc
            .sql(
                """
                SELECT id, available
                  FROM ledger_lot
                 WHERE tenant_id = :tenantId
                   AND customer_id = :customerId
                   AND available > 0
                   AND expires_at <= now()
                 ORDER BY id ASC
                 FOR UPDATE
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getLong("available") }
            .list()

    fun markLotExpired(lotId: UUID) {
        jdbc
            .sql("UPDATE ledger_lot SET expired = expired + available, available = 0 WHERE id = :id")
            .param("id", lotId)
            .update()
    }

    fun holdFromLot(
        lotId: UUID,
        amount: Long,
    ) {
        jdbc
            .sql("UPDATE ledger_lot SET available = available - :amt, held = held + :amt WHERE id = :id")
            .param("amt", amount)
            .param("id", lotId)
            .update()
    }

    fun releaseHeldToAvailable(
        lotId: UUID,
        amount: Long,
    ) {
        jdbc
            .sql("UPDATE ledger_lot SET held = held - :amt, available = available + :amt WHERE id = :id")
            .param("amt", amount)
            .param("id", lotId)
            .update()
    }

    fun releaseHeldToExpired(
        lotId: UUID,
        amount: Long,
    ) {
        jdbc
            .sql("UPDATE ledger_lot SET held = held - :amt, expired = expired + :amt WHERE id = :id")
            .param("amt", amount)
            .param("id", lotId)
            .update()
    }

    fun consumeFromHeld(
        lotId: UUID,
        used: Long,
        newConsumed: Long,
        newRecognized: Long,
    ) {
        jdbc
            .sql(
                """
                UPDATE ledger_lot
                   SET held = held - :used, consumed = :newConsumed, recognized_minor = :newRec
                 WHERE id = :id
                """.trimIndent(),
            ).param("used", used)
            .param("newConsumed", newConsumed)
            .param("newRec", newRecognized)
            .param("id", lotId)
            .update()
    }

    fun consumeFromAvailable(
        lotId: UUID,
        taken: Long,
        newConsumed: Long,
        newRecognized: Long,
    ) {
        jdbc
            .sql(
                """
                UPDATE ledger_lot
                   SET available = available - :taken, consumed = :newConsumed, recognized_minor = :newRec
                 WHERE id = :id
                """.trimIndent(),
            ).param("taken", taken)
            .param("newConsumed", newConsumed)
            .param("newRec", newRecognized)
            .param("id", lotId)
            .update()
    }

    fun deductAvailableAsRefunded(
        lotId: UUID,
        amount: Long,
    ) {
        jdbc
            .sql("UPDATE ledger_lot SET available = available - :amt, refunded = refunded + :amt WHERE id = :id")
            .param("amt", amount)
            .param("id", lotId)
            .update()
    }

    fun updateAfterSettlement(
        lotId: UUID,
        available: Long,
        consumed: Long,
        recognized: Long,
    ) {
        jdbc
            .sql(
                """
                UPDATE ledger_lot
                   SET available = :available, consumed = :consumed, recognized_minor = :recognized
                 WHERE id = :id
                """.trimIndent(),
            ).param("available", available)
            .param("consumed", consumed)
            .param("recognized", recognized)
            .param("id", lotId)
            .update()
    }

    fun insertConsumption(record: LotConsumptionInsert) {
        jdbc
            .sql(
                """
                INSERT INTO lot_consumption (txn_id, lot_id, feature, amount, revenue_minor, occurred_at)
                VALUES (:txnId, :lotId, :feature, :amount, :revenueMinor, COALESCE(CAST(:occurredAt AS timestamptz), now()))
                """.trimIndent(),
            ).param("txnId", record.txnId)
            .param("lotId", record.lotId)
            .param("feature", record.feature)
            .param("amount", record.amount)
            .param("revenueMinor", record.revenueMinor)
            .param("occurredAt", nullableTimestampParam(record.occurredAt))
            .update()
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
        jdbc
            .sql(
                """
                INSERT INTO arrears_item (
                  txn_id, tenant_id, customer_id, feature, amount, settled, occurred_at, reason, shortfall_limit, owed_before
                )
                VALUES (:txnId, :tenantId, :customerId, :feature, :amount, 0,
                        COALESCE(CAST(:occurredAt AS timestamptz), now()), :reason, :shortfallLimit, :owedBefore)
                """.trimIndent(),
            ).param("txnId", txnId)
            .param("reason", reason.name)
            .param("shortfallLimit", SqlParameterValue(Types.BIGINT, shortfallLimit))
            .param("owedBefore", SqlParameterValue(Types.BIGINT, owedBefore))
            .param("tenantId", tenantId)
            .param("customerId", customerId)
            .param("feature", feature)
            .param("amount", amount)
            .param("occurredAt", nullableTimestampParam(occurredAt))
            .update()
    }

    fun lockUnsettledArrears(
        tenantId: UUID,
        customerId: String,
    ): List<ArrearsRow> =
        jdbc
            .sql(
                """
                SELECT id, txn_id, feature, amount, settled, occurred_at
                  FROM arrears_item
                 WHERE tenant_id = :tenantId AND customer_id = :customerId AND settled < amount
                 ORDER BY txn_id ASC, id ASC
                 FOR UPDATE
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .query { rs, _ ->
                ArrearsRow(
                    id = rs.getLong("id"),
                    txnId = rs.getObject("txn_id", UUID::class.java),
                    feature = rs.getString("feature"),
                    amount = rs.getLong("amount"),
                    settled = rs.getLong("settled"),
                    occurredAt = rs.getTimestamp("occurred_at").toInstant(),
                )
            }.list()

    fun incrementArrearsSettled(
        itemId: Long,
        paid: Long,
    ) {
        jdbc
            .sql("UPDATE arrears_item SET settled = settled + :paid WHERE id = :id")
            .param("paid", paid)
            .param("id", itemId)
            .update()
    }

    /** Outstanding Arrears that count toward the shortfall limit (everything except outage Arrears). */
    fun sumOutstandingNonOutageArrears(
        tenantId: UUID,
        customerId: String,
    ): Long =
        jdbc
            .sql(
                """
                SELECT COALESCE(SUM(amount - settled), 0)
                  FROM arrears_item
                 WHERE tenant_id = :tenantId AND customer_id = :customerId
                   AND settled < amount AND reason <> 'OUTAGE'
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .query(Long::class.java)
            .single()

    /** Open (unsettled) Arrears items, which a manual settlement can pay. */
    fun sumOpenArrears(
        tenantId: UUID,
        customerId: String,
    ): Long =
        jdbc
            .sql(
                """
                SELECT COALESCE(SUM(amount - settled), 0)
                  FROM arrears_item
                 WHERE tenant_id = :tenantId AND customer_id = :customerId AND settled < amount
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .query(Long::class.java)
            .single()

    fun postpaidLotExists(
        tenantId: UUID,
        paymentRef: String,
    ): Boolean =
        jdbc
            .sql("SELECT EXISTS (SELECT 1 FROM ledger_lot WHERE tenant_id = :tenantId AND source_type = 'POSTPAID' AND source_ref = :ref)")
            .param("tenantId", tenantId)
            .param("ref", paymentRef)
            .query(Boolean::class.java)
            .single()

    fun insertUncollected(
        tenantId: UUID,
        customerId: String,
        feature: String,
        txnId: UUID?,
        reservationId: UUID?,
        amount: Long,
        occurredAt: Instant?,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO uncollected_usage (tenant_id, customer_id, feature, txn_id, reservation_id, amount, occurred_at)
                VALUES (:tenantId, :customerId, :feature, :txnId, :reservationId, :amount,
                        COALESCE(CAST(:occurredAt AS timestamptz), now()))
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .param("feature", feature)
            .param("txnId", SqlParameterValue(Types.OTHER, txnId))
            .param("reservationId", SqlParameterValue(Types.OTHER, reservationId))
            .param("amount", amount)
            .param("occurredAt", nullableTimestampParam(occurredAt))
            .update()
    }

    fun findCustomerId(
        tenantId: UUID,
        lotId: UUID,
    ): String? =
        jdbc
            .sql("SELECT customer_id FROM ledger_lot WHERE id = :id AND tenant_id = :tenantId")
            .param("id", lotId)
            .param("tenantId", tenantId)
            .query(String::class.java)
            .optional()
            .orElse(null)

    fun lockForRefund(
        tenantId: UUID,
        lotId: UUID,
    ): RefundLotRow =
        jdbc
            .sql(
                """
                SELECT id, available, expired, paid_minor, recognized_minor, refunded_minor,
                       (expires_at IS NOT NULL AND expires_at + interval '5 years' < now()) AS refund_window_closed
                  FROM ledger_lot
                 WHERE id = :id AND tenant_id = :tenantId
                 FOR UPDATE
                """.trimIndent(),
            ).param("id", lotId)
            .param("tenantId", tenantId)
            .query { rs, _ ->
                RefundLotRow(
                    id = rs.getObject("id", UUID::class.java),
                    available = rs.getLong("available"),
                    expired = rs.getLong("expired"),
                    paidMinor = rs.getLong("paid_minor"),
                    recognizedMinor = rs.getLong("recognized_minor"),
                    refundedMinor = rs.getLong("refunded_minor"),
                    refundWindowClosed = rs.getBoolean("refund_window_closed"),
                )
            }.single()

    fun applyAvailableRefund(
        lotId: UUID,
        amount: Long,
        refundedMinor: Long,
    ) {
        jdbc
            .sql(
                """
                UPDATE ledger_lot
                   SET available = available - :amt,
                       refunded = refunded + :amt,
                       refunded_minor = refunded_minor + :refMinor
                 WHERE id = :id
                """.trimIndent(),
            ).param("amt", amount)
            .param("refMinor", refundedMinor)
            .param("id", lotId)
            .update()
    }

    fun applyExpiredRefund(
        lotId: UUID,
        amount: Long,
        refundedMinor: Long,
    ) {
        jdbc
            .sql(
                """
                UPDATE ledger_lot
                   SET expired = expired - :amt,
                       refunded = refunded + :amt,
                       refunded_minor = refunded_minor + :refMinor
                 WHERE id = :id
                """.trimIndent(),
            ).param("amt", amount)
            .param("refMinor", refundedMinor)
            .param("id", lotId)
            .update()
    }

    fun findActiveOrHeldLots(
        tenantId: UUID,
        customerId: String,
    ): List<LedgerLot> =
        jdbc
            .sql(
                """
                SELECT id, tenant_id, customer_id, granted, available, held, consumed, expired, refunded,
                       paid_minor, recognized_minor, refunded_minor, expires_at, source_type, source_ref
                  FROM ledger_lot
                 WHERE tenant_id = :tenantId AND customer_id = :customerId
                   AND (available > 0 OR held > 0)
                 ORDER BY expires_at NULLS LAST, id ASC
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .query { rs, _ ->
                LedgerLot(
                    id = rs.getObject("id", UUID::class.java),
                    tenantId = rs.getObject("tenant_id", UUID::class.java),
                    customerId = rs.getString("customer_id"),
                    granted = LedgerAmount(rs.getLong("granted")),
                    available = LedgerAmount(rs.getLong("available")),
                    held = LedgerAmount(rs.getLong("held")),
                    consumed = LedgerAmount(rs.getLong("consumed")),
                    expired = LedgerAmount(rs.getLong("expired")),
                    refunded = LedgerAmount(rs.getLong("refunded")),
                    paidMinor = rs.getLong("paid_minor"),
                    recognizedMinor = rs.getLong("recognized_minor"),
                    refundedMinor = rs.getLong("refunded_minor"),
                    expiresAt = rs.getTimestamp("expires_at")?.toInstant(),
                    sourceType = LotSourceType.valueOf(rs.getString("source_type")),
                    sourceRef = rs.getString("source_ref"),
                )
            }.list()

    private fun nullableTimestampParam(instant: Instant?): SqlParameterValue =
        SqlParameterValue(
            Types.TIMESTAMP_WITH_TIMEZONE,
            instant?.let { OffsetDateTime.ofInstant(it, ZoneOffset.UTC) },
        )
}
