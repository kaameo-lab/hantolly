package com.hantolly.ledger

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/**
 * Background sweepers for reservation expiration, idle lot expiration, and 3-stage expiry notices.
 *
 * All mutating paths obey ADR-0003: candidate IDs are fetched without locks, then each unit of
 * work runs in its own short READ COMMITTED transaction acquiring account(WALLET) FOR UPDATE first.
 */
class LedgerMaintenanceService(
    private val jdbc: JdbcClient,
    private val ledger: LedgerEngine,
    transactionManager: PlatformTransactionManager,
) {
    private val accountRepo = LedgerAccountRepository(jdbc)
    private val journalRepo = JournalRepository(jdbc)

    private val readCommittedTx =
        TransactionTemplate(transactionManager).apply {
            isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRED
        }

    fun expireReservations(limit: Int = 100): Int {
        val candidates =
            jdbc
                .sql(
                    """
                    SELECT id, tenant_id
                      FROM reservation
                     WHERE status = 'HELD' AND expires_at <= now()
                     ORDER BY expires_at ASC
                     LIMIT :limit
                    """.trimIndent(),
                ).param("limit", limit)
                .query { rs, _ ->
                    rs.getObject("id", UUID::class.java) to rs.getObject("tenant_id", UUID::class.java)
                }.list()

        var expiredCount = 0
        for ((resId, tenantId) in candidates) {
            try {
                ledger.release(ReleaseCommand(tenantId = tenantId, reservationId = resId, markExpired = true))
                expiredCount++
            } catch (_: ReservationExpiredException) {
                // Already expired by a concurrent sweeper
            } catch (_: ReservationAlreadyFinalizedException) {
                // Already committed or released by an online request
            }
        }
        return expiredCount
    }

    fun expireIdleLots(limit: Int = 100): Int {
        val customers =
            jdbc
                .sql(
                    """
                    SELECT DISTINCT tenant_id, customer_id
                      FROM ledger_lot
                     WHERE available > 0 AND expires_at <= now()
                     LIMIT :limit
                    """.trimIndent(),
                ).param("limit", limit)
                .query { rs, _ ->
                    rs.getObject("tenant_id", UUID::class.java) to rs.getString("customer_id")
                }.list()

        return customers.count { (tenantId, customerId) ->
            ledger.expireCustomerOverdueLots(tenantId, customerId).micros > 0L
        }
    }

    /**
     * Scans paid active lots nearing expiration and emits up to three staged outbox notices
     * (D30, D7, D1) without duplicates.
     */
    fun emitExpiryNotices(limit: Int = 200): Int {
        val candidates =
            jdbc
                .sql(
                    """
                    SELECT id, tenant_id, customer_id
                      FROM ledger_lot
                     WHERE paid_minor > 0
                       AND available > 0
                       AND expires_at IS NOT NULL
                       AND expires_at > now()
                       AND expires_at <= now() + interval '30 days'
                       AND notify_stage <> 'D1'
                     ORDER BY expires_at ASC, id ASC
                     LIMIT :limit
                    """.trimIndent(),
                ).param("limit", limit)
                .query { rs, _ ->
                    NoticeCandidate(
                        lotId = rs.getObject("id", UUID::class.java),
                        tenantId = rs.getObject("tenant_id", UUID::class.java),
                        customerId = rs.getString("customer_id"),
                    )
                }.list()

        return candidates.count { emitNoticeForLot(it) }
    }

    private fun emitNoticeForLot(candidate: NoticeCandidate): Boolean =
        readCommittedTx.execute {
            accountRepo.lockWalletIfExists(candidate.tenantId, candidate.customerId)

            val row = lockExpiringLot(candidate.lotId) ?: return@execute false
            if (row.targetStage.rank <= row.currentStage.rank) {
                return@execute false
            }

            jdbc
                .sql("UPDATE ledger_lot SET notify_stage = :stage WHERE id = :id")
                .param("stage", row.targetStage.name)
                .param("id", candidate.lotId)
                .update()

            journalRepo.recordExpiringOutbox(
                tenantId = candidate.tenantId,
                lotId = candidate.lotId,
                customerId = candidate.customerId,
                stage = row.targetStage.name,
                availableMicros = row.available,
                expiresAt = row.expiresAt,
            )
            true
        }

    private fun lockExpiringLot(lotId: UUID): LockedNoticeRow? =
        jdbc
            .sql(
                """
                SELECT available, notify_stage, expires_at,
                       CASE
                         WHEN expires_at <= now() + interval '1 day'  THEN 'D1'
                         WHEN expires_at <= now() + interval '7 days' THEN 'D7'
                         WHEN expires_at <= now() + interval '30 days' THEN 'D30'
                         ELSE 'NONE'
                       END AS target_stage
                  FROM ledger_lot
                 WHERE id = :id
                   AND paid_minor > 0
                   AND available > 0
                   AND expires_at IS NOT NULL
                   AND expires_at > now()
                 FOR UPDATE
                """.trimIndent(),
            ).param("id", lotId)
            .query { rs, _ ->
                LockedNoticeRow(
                    available = rs.getLong("available"),
                    currentStage = NotifyStage.valueOf(rs.getString("notify_stage")),
                    targetStage = NotifyStage.valueOf(rs.getString("target_stage")),
                    expiresAt = rs.getTimestamp("expires_at").toInstant(),
                )
            }.optional()
            .orElse(null)

    private enum class NotifyStage(
        val rank: Int,
    ) {
        NONE(0),
        D30(1),
        D7(2),
        D1(3),
    }

    private data class NoticeCandidate(
        val lotId: UUID,
        val tenantId: UUID,
        val customerId: String,
    )

    private data class LockedNoticeRow(
        val available: Long,
        val currentStage: NotifyStage,
        val targetStage: NotifyStage,
        val expiresAt: Instant,
    )
}
