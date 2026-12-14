package com.hantolly.proof

import com.hantolly.core.LedgerAmount
import com.hantolly.core.UuidV7
import com.hantolly.ledger.AdjustCommand
import com.hantolly.ledger.CommitCommand
import com.hantolly.ledger.DebitCommand
import com.hantolly.ledger.GrantCommand
import com.hantolly.ledger.InsufficientBalanceException
import com.hantolly.ledger.InsufficientLotUnitsException
import com.hantolly.ledger.LedgerEngine
import com.hantolly.ledger.LedgerMaintenanceService
import com.hantolly.ledger.LotSourceType
import com.hantolly.ledger.RefundCommand
import com.hantolly.ledger.RefundExceedsPaidException
import com.hantolly.ledger.RefundSource
import com.hantolly.ledger.RefundWindowExpiredException
import com.hantolly.ledger.ReleaseCommand
import com.hantolly.ledger.ReservationAlreadyFinalizedException
import com.hantolly.ledger.ReservationExpiredException
import com.hantolly.ledger.ReserveCommand
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LedgerProofWeek2Test {
    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer =
            PostgreSQLContainer("postgres:16-alpine")
                .withDatabaseName("hantolly_proof_w2")
                .withUsername("hantolly")
                .withPassword("hantolly")
    }

    private lateinit var dataSource: HikariDataSource
    private lateinit var jdbc: JdbcClient
    private lateinit var txManager: DataSourceTransactionManager
    private lateinit var ledger: LedgerEngine
    private lateinit var maintenance: LedgerMaintenanceService
    private lateinit var invariants: InvariantChecker

    @BeforeAll
    fun setUp() {
        val cfg =
            HikariConfig().apply {
                jdbcUrl = postgres.jdbcUrl
                username = postgres.username
                password = postgres.password
                maximumPoolSize = 32
            }
        dataSource = HikariDataSource(cfg)

        Flyway
            .configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate()

        jdbc = JdbcClient.create(dataSource)
        txManager = DataSourceTransactionManager(dataSource)
        ledger = LedgerEngine(jdbc, txManager)
        maintenance = LedgerMaintenanceService(jdbc, ledger, txManager)
        invariants = InvariantChecker(jdbc)
    }

    @AfterAll
    fun tearDown() {
        dataSource.close()
    }

    @Test
    fun `S6 concurrent reserve, commit, debit, and expiry sweepers across lot expiration preserve I8 and zero deadlocks`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_s6"
        val expiryBoundary = Instant.now().plusMillis(900)

        // 10 short-lived lots expiring simultaneously + 1 long-lived fallback lot
        repeat(10) { idx ->
            ledger.grant(
                GrantCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    amount = LedgerAmount(50_000L), // 50 credits each
                    paidMinor = 500L,
                    expiresAt = expiryBoundary,
                    sourceType = LotSourceType.SUBSCRIPTION,
                    sourceRef = "s6_short_$idx",
                    settleArrearsFirst = true,
                ),
            )
        }
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(200_000L),
                paidMinor = 2_000L,
                expiresAt = Instant.now().plus(90, ChronoUnit.DAYS),
                sourceType = LotSourceType.TOPUP,
                sourceRef = "s6_long",
                settleArrearsFirst = true,
            ),
        )

        val stop = AtomicBoolean(false)
        val seq = AtomicInteger(0)
        val unexpectedErrors = mutableListOf<Throwable>()

        Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            val workers =
                (1..16).map { workerIdx ->
                    pool.submit {
                        while (!stop.get()) {
                            val n = seq.incrementAndGet()
                            try {
                                when (workerIdx % 4) {
                                    0, 1 -> {
                                        val res =
                                            ledger.reserve(
                                                ReserveCommand(
                                                    tenantId = tenantId,
                                                    customerId = customerId,
                                                    feature = "doc.summary",
                                                    idemKey = "s6_res_$n",
                                                    quantity = 2L,
                                                    unitPrice = LedgerAmount(1_000L),
                                                    priceFrom = Instant.now().minus(1, ChronoUnit.MINUTES),
                                                    ttlSeconds = 1L,
                                                ),
                                            )
                                        if (n % 3 == 0) {
                                            ledger.release(ReleaseCommand(tenantId, res.reservationId))
                                        } else {
                                            val qtyActual = if (n % 2 == 0) 2L else 1L
                                            ledger.commit(CommitCommand(tenantId, res.reservationId, quantityActual = qtyActual))
                                        }
                                    }

                                    2 -> {
                                        ledger.debit(
                                            DebitCommand(
                                                tenantId = tenantId,
                                                customerId = customerId,
                                                feature = "doc.summary",
                                                quantity = 1L,
                                                unitPrice = LedgerAmount(1_000L),
                                            ),
                                        )
                                    }

                                    3 -> {
                                        maintenance.expireIdleLots(limit = 50)
                                        maintenance.expireReservations(limit = 50)
                                    }
                                }
                            } catch (_: InsufficientBalanceException) {
                                // Expected once balance drains
                            } catch (_: ReservationExpiredException) {
                                // Expected if sweeper expired the 1s reservation first
                            } catch (_: ReservationAlreadyFinalizedException) {
                                // Expected under race with sweeper
                            } catch (e: Throwable) {
                                synchronized(unexpectedErrors) { unexpectedErrors += e }
                            }
                        }
                    }
                }

            // Hammer continuously across the exact expiry boundary (~900ms before and ~900ms after)
            Thread.sleep(1_800)
            stop.set(true)
            workers.forEach { it.get() }
        }

        // Final sweep after boundary
        Thread.sleep(1_100)
        maintenance.expireReservations(limit = 500)
        maintenance.expireIdleLots(limit = 500)

        assertEquals(emptyList(), unexpectedErrors, "Zero deadlocks or unexpected errors allowed in S6")
        assertTrue(seq.get() > 100, "Expected meaningful concurrency volume during S6")
        assertEquals(emptyList(), invariants.checkAll(), "All invariants (including I8a/I8b) must pass after S6")
    }

    @Test
    fun `DEBIT offline arrears accumulate, settle FIFO on grants with original occurred_at, and reconcile origin_key`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_debit"

        // Initial 5 credits (5,000 micros)
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(5_000L),
                paidMinor = 50L,
                sourceType = LotSourceType.TOPUP,
                settleArrearsFirst = true,
            ),
        )

        // Online shortfall and overrun handling is covered by LedgerProofOverrunTest (ADR-0008).

        val t1 = Instant.now().minus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS)
        val t2 = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS)

        // Offline debit #1: 15 credits (5 from wallet + 10 to arrears) for doc.summary at t1
        val d1 =
            ledger.debit(
                DebitCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    feature = "doc.summary",
                    quantity = 15L,
                    unitPrice = LedgerAmount(1_000L),
                    offline = true,
                    occurredAt = t1,
                ),
            )
        assertEquals(LedgerAmount(5_000L), d1.debitedFromWallet)
        assertEquals(LedgerAmount(10_000L), d1.addedToArrears)
        assertEquals(50L, d1.recognizedMinor)
        assertEquals(LedgerAmount.ZERO, d1.walletBalance)
        assertEquals(LedgerAmount(-10_000L), d1.arrearsBalance)

        // Offline debit #2: 5 credits (all to arrears) for img.gen at t2
        val d2 =
            ledger.debit(
                DebitCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    feature = "img.gen",
                    quantity = 5L,
                    unitPrice = LedgerAmount(1_000L),
                    offline = true,
                    occurredAt = t2,
                ),
            )
        assertEquals(LedgerAmount.ZERO, d2.debitedFromWallet)
        assertEquals(LedgerAmount(5_000L), d2.addedToArrears)
        assertEquals(LedgerAmount(-15_000L), d2.arrearsBalance)
        assertEquals(emptyList(), invariants.checkAll())

        // Partial grant of 8 credits -> settles 8 of doc.summary (oldest arrears_item FIFO)
        val g1 =
            ledger.grant(
                GrantCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    amount = LedgerAmount(8_000L),
                    paidMinor = 80L,
                    sourceType = LotSourceType.TOPUP,
                    settleArrearsFirst = true,
                ),
            )
        assertEquals(LedgerAmount(8_000L), g1.settledArrears)
        assertEquals(LedgerAmount.ZERO, g1.walletBalance)
        assertEquals(LedgerAmount(-7_000L), g1.arrearsBalance)
        assertEquals(emptyList(), invariants.checkAll())

        // Second grant of 20 credits -> settles remaining 2 of doc.summary + 5 of img.gen, leaves 13 in wallet
        val g2 =
            ledger.grant(
                GrantCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    amount = LedgerAmount(20_000L),
                    paidMinor = 200L,
                    sourceType = LotSourceType.TOPUP,
                    settleArrearsFirst = true,
                ),
            )
        assertEquals(LedgerAmount(7_000L), g2.settledArrears)
        assertEquals(LedgerAmount(13_000L), g2.walletBalance)
        assertEquals(LedgerAmount.ZERO, g2.arrearsBalance)

        // Verify lot_consumption preserved original offline occurred_at timestamps for margin attribution
        val settledRows =
            jdbc
                .sql(
                    """
                    SELECT lc.feature, lc.amount, lc.revenue_minor, lc.occurred_at
                      FROM lot_consumption lc
                      JOIN journal_txn t ON t.id = lc.txn_id
                     WHERE t.tenant_id = :t AND t.type = 'SETTLE'
                     ORDER BY lc.id ASC
                    """.trimIndent(),
                ).param("t", tenantId)
                .query { rs, _ ->
                    Triple(
                        rs.getString("feature"),
                        rs.getLong("amount"),
                        rs.getTimestamp("occurred_at").toInstant(),
                    )
                }.list()

        assertEquals(
            listOf(
                Triple("doc.summary", 8_000L, t1),
                Triple("doc.summary", 2_000L, t1),
                Triple("img.gen", 5_000L, t2),
            ),
            settledRows,
        )

        // origin_key reconciliation: HELD reservation committed without double-debiting; second flush is no-op
        val res =
            ledger.reserve(
                ReserveCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    feature = "doc.summary",
                    idemKey = "orig_timeout_key_1",
                    quantity = 3L,
                    unitPrice = LedgerAmount(1_000L),
                    priceFrom = Instant.now().minus(1, ChronoUnit.MINUTES),
                ),
            )
        val firstFlush =
            ledger.debit(
                DebitCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    feature = "doc.summary",
                    quantity = 3L,
                    unitPrice = LedgerAmount(1_000L),
                    originKey = "orig_timeout_key_1",
                    offline = true,
                ),
            )
        assertEquals(res.reservationId, firstFlush.reconciledReservationId)
        assertEquals(LedgerAmount(3_000L), firstFlush.debitedFromWallet)
        assertEquals(LedgerAmount(10_000L), firstFlush.walletBalance)

        val secondFlush =
            ledger.debit(
                DebitCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    feature = "doc.summary",
                    quantity = 3L,
                    unitPrice = LedgerAmount(1_000L),
                    originKey = "orig_timeout_key_1",
                    offline = true,
                ),
            )
        assertEquals(res.reservationId, secondFlush.reconciledReservationId)
        assertNull(secondFlush.txnId, "Already committed reservation must be a clean no-op")
        assertEquals(LedgerAmount(10_000L), secondFlush.walletBalance)
        assertEquals(emptyList(), invariants.checkAll())
    }

    @Test
    fun `REFUND enforces paid bounds and 5-year post-expiry window, and ADJUST preserves all invariants`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_refund"

        // Grant 1,000 credits for 10,000 KRW; consume 400 credits (4,000 KRW recognized)
        val grant =
            ledger.grant(
                GrantCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    amount = LedgerAmount(1_000_000L),
                    paidMinor = 10_000L,
                    sourceType = LotSourceType.TOPUP,
                    settleArrearsFirst = true,
                ),
            )
        ledger.debit(
            DebitCommand(
                tenantId = tenantId,
                customerId = customerId,
                feature = "doc.summary",
                quantity = 400L,
                unitPrice = LedgerAmount(1_000L),
            ),
        )

        // Trying to refund 6,001 KRW (exceeds remaining 6,000 KRW) must fail
        assertFailsWith<RefundExceedsPaidException> {
            ledger.refund(
                RefundCommand(
                    tenantId = tenantId,
                    lotId = grant.lotId,
                    source = RefundSource.AVAILABLE,
                    amount = LedgerAmount(600_000L),
                    refundedMinor = 6_001L,
                    actor = "ops_admin",
                    reason = "over-refund guard",
                ),
            )
        }

        // Valid partial refund of 600 credits with 10% cancellation fee (5,400 KRW refunded)
        val availRefund =
            ledger.refund(
                RefundCommand(
                    tenantId = tenantId,
                    lotId = grant.lotId,
                    source = RefundSource.AVAILABLE,
                    amount = LedgerAmount(600_000L),
                    refundedMinor = 5_400L,
                    actor = "ops_admin",
                    reason = "partial refund 10% fee",
                ),
            )
        assertEquals(LedgerAmount.ZERO, availRefund.walletBalance)
        assertEquals(5_400L, availRefund.refundedMinor)

        // Post-expiry refund within 5 years (lazy expiry moves overdue available -> expired first)
        val expiredRecent =
            ledger.grant(
                GrantCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    amount = LedgerAmount(100_000L),
                    paidMinor = 1_000L,
                    expiresAt = Instant.now().minus(10, ChronoUnit.DAYS),
                    sourceType = LotSourceType.TOPUP,
                    settleArrearsFirst = true,
                ),
            )
        // AVAILABLE refund on an expired lot must fail
        assertFailsWith<InsufficientLotUnitsException> {
            ledger.refund(
                RefundCommand(
                    tenantId = tenantId,
                    lotId = expiredRecent.lotId,
                    source = RefundSource.AVAILABLE,
                    amount = LedgerAmount(100_000L),
                    refundedMinor = 900L,
                    actor = "ops_admin",
                    reason = "should fail because lot is expired",
                ),
            )
        }
        // EXPIRED refund within 5 years succeeds (90% return = 900 KRW)
        val expiredRefund =
            ledger.refund(
                RefundCommand(
                    tenantId = tenantId,
                    lotId = expiredRecent.lotId,
                    source = RefundSource.EXPIRED,
                    amount = LedgerAmount(100_000L),
                    refundedMinor = 900L,
                    actor = "ops_admin",
                    reason = "post-expiry 90% refund",
                ),
            )
        assertEquals(900L, expiredRefund.refundedMinor)

        // Post-expiry refund older than 5 years must be rejected
        val expiredOld =
            ledger.grant(
                GrantCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    amount = LedgerAmount(100_000L),
                    paidMinor = 1_000L,
                    expiresAt = Instant.now().minus(365L * 5 + 10, ChronoUnit.DAYS),
                    sourceType = LotSourceType.TOPUP,
                    settleArrearsFirst = true,
                ),
            )
        assertFailsWith<RefundWindowExpiredException> {
            ledger.refund(
                RefundCommand(
                    tenantId = tenantId,
                    lotId = expiredOld.lotId,
                    source = RefundSource.EXPIRED,
                    amount = LedgerAmount(100_000L),
                    refundedMinor = 900L,
                    actor = "ops_admin",
                    reason = "past 5 year window",
                ),
            )
        }

        // ADJUST: create arrears via offline debit; a free (unpaid) goodwill ADJUST must NOT settle them (ADR-0008)
        ledger.debit(
            DebitCommand(
                tenantId = tenantId,
                customerId = customerId,
                feature = "doc.summary",
                quantity = 5L,
                unitPrice = LedgerAmount(1_000L),
                offline = true,
            ),
        )
        val posAdj =
            ledger.adjust(
                AdjustCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    delta = LedgerAmount(20_000L),
                    actor = "ops_admin",
                    reason = "goodwill adjustment",
                    settleArrearsFirst = true,
                ),
            )
        assertNotNull(posAdj.createdLotId)
        assertEquals(LedgerAmount.ZERO, posAdj.settledArrears)
        assertEquals(LedgerAmount(20_000L), posAdj.walletBalance)
        assertEquals(LedgerAmount(-5_000L), posAdj.arrearsBalance)

        val negAdj =
            ledger.adjust(
                AdjustCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    delta = LedgerAmount(-4_000L),
                    actor = "ops_admin",
                    reason = "clawback adjustment",
                    settleArrearsFirst = true,
                ),
            )
        assertNull(negAdj.createdLotId)
        assertEquals(LedgerAmount(16_000L), negAdj.walletBalance)

        assertEquals(emptyList(), invariants.checkAll())
    }

    @Test
    fun `reservation expiry sweeper and 3-stage paid lot expiry notices are idempotent`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_maint"

        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(50_000L),
                paidMinor = 500L,
                expiresAt = Instant.now().plus(25, ChronoUnit.DAYS), // D30
                sourceType = LotSourceType.TOPUP,
                settleArrearsFirst = true,
            ),
        )
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(50_000L),
                paidMinor = 500L,
                expiresAt = Instant.now().plus(5, ChronoUnit.DAYS), // D7
                sourceType = LotSourceType.TOPUP,
                settleArrearsFirst = true,
            ),
        )
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(50_000L),
                paidMinor = 500L,
                expiresAt = Instant.now().plus(12, ChronoUnit.HOURS), // D1
                sourceType = LotSourceType.TOPUP,
                settleArrearsFirst = true,
            ),
        )
        // Promo lot (paidMinor = 0) and already-expired lot must NOT emit notices
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(50_000L),
                paidMinor = 0L,
                expiresAt = Instant.now().plus(12, ChronoUnit.HOURS),
                sourceType = LotSourceType.PROMO,
                settleArrearsFirst = true,
            ),
        )
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(50_000L),
                paidMinor = 500L,
                expiresAt = Instant.now().minus(1, ChronoUnit.HOURS),
                sourceType = LotSourceType.TOPUP,
                settleArrearsFirst = true,
            ),
        )

        // Reservation expiring in 1 second
        val res =
            ledger.reserve(
                ReserveCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    feature = "doc.summary",
                    idemKey = "maint_exp_res_1",
                    quantity = 10L,
                    unitPrice = LedgerAmount(1_000L),
                    priceFrom = Instant.now().minus(1, ChronoUnit.MINUTES),
                    ttlSeconds = 1L,
                ),
            )
        Thread.sleep(1_200)
        val expiredCount = maintenance.expireReservations(limit = 50)
        assertTrue(expiredCount >= 1)
        assertFailsWith<ReservationExpiredException> {
            ledger.commit(CommitCommand(tenantId, res.reservationId))
        }

        // First notice scan emits exactly 3 paid expiring lots (D30, D7, D1); second emits 0
        val firstEmit = maintenance.emitExpiryNotices(limit = 50)
        assertEquals(3, firstEmit)
        val secondEmit = maintenance.emitExpiryNotices(limit = 50)
        assertEquals(0, secondEmit)

        val stages =
            jdbc
                .sql(
                    """
                    SELECT payload->>'stage'
                      FROM outbox
                     WHERE tenant_id = :t AND topic = 'ledger.lot.expiring'
                     ORDER BY id ASC
                    """.trimIndent(),
                ).param("t", tenantId)
                .query(String::class.java)
                .list()
        assertEquals(setOf("D30", "D7", "D1"), stages.toSet())

        assertEquals(emptyList(), invariants.checkAll())
    }

    @Test
    fun `regression - cross-customer originKey is never reconciled and control-char customerId produces valid JSONB outbox`() {
        val tenantId = UuidV7.generate()
        val alice = "user_\"alice\"\nline2\t\\"
        val bob = "user_bob"

        // Grant with quotes, newline, tab, and backslash in customerId -> must write valid JSONB via jsonb_build_object
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = alice,
                amount = LedgerAmount(20_000L),
                paidMinor = 200L,
                expiresAt = Instant.now().plus(12, ChronoUnit.HOURS),
                sourceType = LotSourceType.TOPUP,
                settleArrearsFirst = true,
            ),
        )
        val storedCustomer =
            jdbc
                .sql("SELECT payload->>'customer_id' FROM outbox WHERE tenant_id = :t AND topic = 'ledger.granted'")
                .param("t", tenantId)
                .query(String::class.java)
                .single()
        assertEquals(alice, storedCustomer)

        // Expiring notice outbox also handles control characters cleanly
        assertTrue(maintenance.emitExpiryNotices(limit = 50) >= 1)
        val expiringCustomer =
            jdbc
                .sql("SELECT payload->>'customer_id' FROM outbox WHERE tenant_id = :t AND topic = 'ledger.lot.expiring'")
                .param("t", tenantId)
                .query(String::class.java)
                .single()
        assertEquals(alice, expiringCustomer)

        // Alice holds a reservation under idemKey "shared_key"
        val aliceRes =
            ledger.reserve(
                ReserveCommand(
                    tenantId = tenantId,
                    customerId = alice,
                    feature = "doc.summary",
                    idemKey = "shared_key",
                    quantity = 5L,
                    unitPrice = LedgerAmount(1_000L),
                    priceFrom = Instant.now().minus(1, ChronoUnit.MINUTES),
                ),
            )

        // Bob mistakenly passes Alice's originKey on offline debit -> must NOT reconcile Alice's reservation
        val bobDebit =
            ledger.debit(
                DebitCommand(
                    tenantId = tenantId,
                    customerId = bob,
                    feature = "doc.summary",
                    quantity = 5L,
                    unitPrice = LedgerAmount(1_000L),
                    originKey = "shared_key",
                    offline = true,
                ),
            )
        assertNull(bobDebit.reconciledReservationId, "Bob must never reconcile Alice's reservation")
        assertEquals(LedgerAmount(-5_000L), bobDebit.arrearsBalance)

        // Alice's reservation must still be HELD and committable by Alice
        val aliceCommit = ledger.commit(CommitCommand(tenantId, aliceRes.reservationId))
        assertEquals(LedgerAmount(5_000L), aliceCommit.committedAmount)
        assertEquals(emptyList(), invariants.checkAll())
    }
}
