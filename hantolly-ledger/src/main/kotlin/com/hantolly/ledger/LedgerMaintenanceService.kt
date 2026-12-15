package com.hantolly.ledger

import com.hantolly.schema.jooq.tables.references.LEDGER_LOT
import com.hantolly.schema.jooq.tables.references.RESERVATION
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.types.DayToSecond
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Background sweepers for reservation expiration, idle lot expiration, and 3-stage expiry notices.
 *
 * All mutating paths obey ADR-0003: candidate IDs are fetched without locks, then each unit of
 * work runs in its own short READ COMMITTED transaction acquiring account(WALLET) FOR UPDATE first.
 */
class LedgerMaintenanceService(
    private val dsl: DSLContext,
    private val ledger: LedgerEngine,
    transactionManager: PlatformTransactionManager,
) {
    private val accountRepo = LedgerAccountRepository(dsl)
    private val journalRepo = JournalRepository(dsl)
    private val l = LEDGER_LOT

    private val readCommittedTx =
        TransactionTemplate(transactionManager).apply {
            isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRED
        }

    fun expireReservations(limit: Int = 100): Int {
        val candidates =
            dsl
                .select(RESERVATION.ID, RESERVATION.TENANT_ID)
                .from(RESERVATION)
                .where(RESERVATION.STATUS.eq(ReservationStatus.HELD.name), RESERVATION.EXPIRES_AT.le(dbNow()))
                .orderBy(RESERVATION.EXPIRES_AT.asc())
                .limit(limit)
                .fetch { it.req(RESERVATION.ID) to it.req(RESERVATION.TENANT_ID) }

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
            dsl
                .selectDistinct(l.TENANT_ID, l.CUSTOMER_ID)
                .from(l)
                .where(l.AVAILABLE.gt(0L), l.EXPIRES_AT.le(dbNow()))
                .limit(limit)
                .fetch { it.req(l.TENANT_ID) to it.req(l.CUSTOMER_ID) }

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
            dsl
                .select(l.ID, l.TENANT_ID, l.CUSTOMER_ID)
                .from(l)
                .where(
                    l.PAID_MINOR.gt(0L),
                    l.AVAILABLE.gt(0L),
                    l.EXPIRES_AT.isNotNull,
                    l.EXPIRES_AT.gt(dbNow()),
                    l.EXPIRES_AT.le(dbNowPlusDays(30)),
                    l.NOTIFY_STAGE.ne(NotifyStage.D1.name),
                ).orderBy(l.EXPIRES_AT.asc(), l.ID.asc())
                .limit(limit)
                .fetch {
                    NoticeCandidate(
                        lotId = it.req(l.ID),
                        tenantId = it.req(l.TENANT_ID),
                        customerId = it.req(l.CUSTOMER_ID),
                    )
                }

        return candidates.count { emitNoticeForLot(it) }
    }

    private fun emitNoticeForLot(candidate: NoticeCandidate): Boolean =
        readCommittedTx.execute {
            accountRepo.lockWalletIfExists(candidate.tenantId, candidate.customerId)

            val row = lockExpiringLot(candidate.lotId) ?: return@execute false
            if (row.targetStage.rank <= row.currentStage.rank) {
                return@execute false
            }

            dsl
                .update(l)
                .set(l.NOTIFY_STAGE, row.targetStage.name)
                .where(l.ID.eq(candidate.lotId))
                .execute()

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

    private fun lockExpiringLot(lotId: UUID): LockedNoticeRow? {
        val targetStage =
            DSL
                .case_()
                .`when`(l.EXPIRES_AT.le(dbNowPlusDays(1)), NotifyStage.D1.name)
                .`when`(l.EXPIRES_AT.le(dbNowPlusDays(7)), NotifyStage.D7.name)
                .`when`(l.EXPIRES_AT.le(dbNowPlusDays(30)), NotifyStage.D30.name)
                .else_(NotifyStage.NONE.name)
                .`as`("target_stage")
        return dsl
            .select(l.AVAILABLE, l.NOTIFY_STAGE, l.EXPIRES_AT, targetStage)
            .from(l)
            .where(
                l.ID.eq(lotId),
                l.PAID_MINOR.gt(0L),
                l.AVAILABLE.gt(0L),
                l.EXPIRES_AT.isNotNull,
                l.EXPIRES_AT.gt(dbNow()),
            ).forUpdate()
            .fetchOne {
                LockedNoticeRow(
                    available = it.req(l.AVAILABLE),
                    currentStage = NotifyStage.valueOf(it.req(l.NOTIFY_STAGE)),
                    targetStage = NotifyStage.valueOf(it.req(targetStage)),
                    expiresAt = it.req(l.EXPIRES_AT).toInstant(),
                )
            }
    }

    private fun dbNowPlusDays(days: Long) = dbNow().plus(DayToSecond.valueOf(Duration.ofDays(days)))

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
