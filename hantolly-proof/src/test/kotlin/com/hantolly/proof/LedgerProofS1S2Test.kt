package com.hantolly.proof

import com.hantolly.core.LedgerAmount
import com.hantolly.core.UuidV7
import com.hantolly.ledger.CommitCommand
import com.hantolly.ledger.GrantCommand
import com.hantolly.ledger.InsufficientBalanceException
import com.hantolly.ledger.LedgerEngine
import com.hantolly.ledger.LotSourceType
import com.hantolly.ledger.ReleaseCommand
import com.hantolly.ledger.ReserveCommand
import com.hantolly.metering.IdempotencyConflictException
import com.hantolly.metering.IdempotencyGuard
import com.hantolly.metering.IdempotencyHasher
import com.hantolly.metering.IdempotentResponse
import com.hantolly.metering.PricingRuleRepository
import com.hantolly.metering.PricingRuleType
import com.hantolly.metering.PricingRuleVersion
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LedgerProofS1S2Test {
    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("hantolly_proof")
                .withUsername("hantolly")
                .withPassword("hantolly")
    }

    private lateinit var dataSource: HikariDataSource
    private lateinit var jdbc: JdbcClient
    private lateinit var txManager: DataSourceTransactionManager
    private lateinit var ledger: LedgerEngine
    private lateinit var idempotency: IdempotencyGuard
    private lateinit var pricingRules: PricingRuleRepository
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
        val dsl = transactionAwareDsl(dataSource)
        idempotency = IdempotencyGuard(dsl, txManager)
        pricingRules = PricingRuleRepository(dsl)
        invariants = InvariantChecker(jdbc)
    }

    @AfterAll
    fun tearDown() {
        dataSource.close()
    }

    @Test
    fun `S1 concurrent reservations never overspend and preserve all invariants`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_s1"
        val totalRequests = System.getProperty("hantolly.proof.s1.requests", "1000").toInt()

        // 1,000 credits (1,000,000 micros), 9,900 KRW paid
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(1_000_000L),
                paidMinor = 9_900L,
                sourceType = LotSourceType.SUBSCRIPTION,
                sourceRef = "sub_s1",
                settleArrearsFirst = true,
            ),
        )
        val price =
            pricingRules.upsert(
                tenantId,
                PricingRuleVersion(
                    feature = "doc.summary",
                    ruleType = PricingRuleType.QUANTITY_X_UNIT,
                    creditsOrUnitPrice = LedgerAmount(5_000L), // 5 credits per unit; quantity=2 => 10 credits per reservation
                    effectiveFrom = Instant.now().minus(1, ChronoUnit.HOURS),
                ),
            )

        val ready = CountDownLatch(totalRequests)
        val start = CountDownLatch(1)
        val succeeded = mutableListOf<UUID>()
        val insufficient = AtomicInteger(0)
        val unexpected = AtomicInteger(0)

        Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            val futures =
                (1..totalRequests).map { idx ->
                    pool.submit {
                        ready.countDown()
                        start.await()
                        try {
                            val res =
                                ledger.reserve(
                                    ReserveCommand(
                                        tenantId = tenantId,
                                        customerId = customerId,
                                        feature = "doc.summary",
                                        idemKey = "s1_req_$idx",
                                        quantity = 2L,
                                        unitPrice = price.creditsOrUnitPrice,
                                        priceFrom = price.effectiveFrom,
                                    ),
                                )
                            synchronized(succeeded) { succeeded += res.reservationId }
                        } catch (_: InsufficientBalanceException) {
                            insufficient.incrementAndGet()
                        } catch (e: Throwable) {
                            unexpected.incrementAndGet()
                            throw e
                        }
                    }
                }
            ready.await()
            start.countDown()
            futures.forEach { it.get() }
        }

        assertEquals(0, unexpected.get(), "No unexpected errors allowed")
        assertEquals(100, succeeded.size, "Exactly 100 reservations of 10 credits must succeed")
        assertEquals(totalRequests - 100, insufficient.get(), "Remaining requests must fail with InsufficientBalance")

        val afterReserve = ledger.getBalance(tenantId, customerId)
        assertEquals(LedgerAmount.ZERO, afterReserve.wallet)
        assertEquals(LedgerAmount(1_000_000L), afterReserve.held)
        assertEquals(emptyList(), invariants.checkAll(), "All invariants must pass after S1 reserve storm")

        // Commit 50 (25 full = 250 credits, 25 partial qty=1 = 125 credits consumed / 125 released), Release 50 (500 released)
        succeeded.take(25).forEach { id ->
            ledger.commit(CommitCommand(tenantId, id, quantityActual = 2L))
        }
        succeeded.drop(25).take(25).forEach { id ->
            ledger.commit(CommitCommand(tenantId, id, quantityActual = 1L))
        }
        succeeded.drop(50).forEach { id ->
            ledger.release(ReleaseCommand(tenantId, id))
        }

        val finalBalance = ledger.getBalance(tenantId, customerId)
        assertEquals(LedgerAmount(625_000L), finalBalance.wallet)
        assertEquals(LedgerAmount.ZERO, finalBalance.held)
        assertEquals(emptyList(), invariants.checkAll(), "All invariants must pass after commits and releases")
    }

    @Test
    fun `S2 concurrent and sequential duplicate idempotency keys execute exactly once`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_s2"
        val uniqueRequests = System.getProperty("hantolly.proof.s2.unique", "200").toInt()

        // Plenty of balance: uniqueRequests * 10 credits
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(uniqueRequests * 10_000L),
                paidMinor = uniqueRequests * 100L,
                sourceType = LotSourceType.TOPUP,
                sourceRef = "topup_s2",
                settleArrearsFirst = true,
            ),
        )
        val price =
            pricingRules.upsert(
                tenantId,
                PricingRuleVersion(
                    feature = "img.gen",
                    ruleType = PricingRuleType.QUANTITY_X_UNIT,
                    creditsOrUnitPrice = LedgerAmount(10_000L),
                    effectiveFrom = Instant.now().minus(1, ChronoUnit.HOURS),
                ),
            )

        Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            for (i in 1..uniqueRequests) {
                val idemKey = "s2_key_$i"
                val payload = """{"customer":"$customerId","feature":"img.gen","seq":$i}"""
                val hash = IdempotencyHasher.sha256(payload)

                // 5 concurrent identical requests at the exact same instant
                val barrier = CountDownLatch(5)
                val go = CountDownLatch(1)
                val concurrentResults =
                    (1..5).map {
                        pool.submit(
                            Callable {
                                barrier.countDown()
                                go.await()
                                idempotency.execute(tenantId, idemKey, "POST:/v1/reservations", hash) {
                                    val res =
                                        ledger.reserve(
                                            ReserveCommand(
                                                tenantId = tenantId,
                                                customerId = customerId,
                                                feature = "img.gen",
                                                idemKey = idemKey,
                                                quantity = 1L,
                                                unitPrice = price.creditsOrUnitPrice,
                                                priceFrom = price.effectiveFrom,
                                            ),
                                        )
                                    IdempotentResponse(201, """{"reservation_id":"${res.reservationId}"}""")
                                }
                            },
                        )
                    }
                barrier.await()
                go.countDown()
                val firstWave = concurrentResults.map { it.get() }

                // 5 sequential replays
                val secondWave =
                    (1..5).map {
                        idempotency.execute(tenantId, idemKey, "POST:/v1/reservations", hash) {
                            error("Replay must never re-execute action")
                        }
                    }

                val allTen = firstWave + secondWave
                assertEquals(1, allTen.count { !it.replayed }, "Key $idemKey must execute exactly once")
                assertEquals(9, allTen.count { it.replayed }, "Key $idemKey must replay 9 times")
                assertEquals(1, allTen.map { it.response.bodyJson }.distinct().size, "All 10 responses must match")
            }
        }

        // Different payload with an existing key must fail with 409 conflict
        assertFailsWith<IdempotencyConflictException> {
            idempotency.execute(
                tenantId = tenantId,
                key = "s2_key_1",
                endpoint = "POST:/v1/reservations",
                requestHash = IdempotencyHasher.sha256("""{"tampered":true}"""),
            ) {
                error("Must not execute on conflict")
            }
        }

        // Balance is now 0; a failing request must roll back its idempotency key so retry succeeds after grant
        val retryKey = "s2_retry_after_402"
        val retryHash = IdempotencyHasher.sha256("""{"retry":true}""")
        assertFailsWith<InsufficientBalanceException> {
            idempotency.execute(tenantId, retryKey, "POST:/v1/reservations", retryHash) {
                ledger.reserve(
                    ReserveCommand(
                        tenantId = tenantId,
                        customerId = customerId,
                        feature = "img.gen",
                        idemKey = retryKey,
                        quantity = 1L,
                        unitPrice = price.creditsOrUnitPrice,
                        priceFrom = price.effectiveFrom,
                    ),
                )
                IdempotentResponse(201, "{}")
            }
        }
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = customerId,
                amount = LedgerAmount(10_000L),
                paidMinor = 100L,
                sourceType = LotSourceType.TOPUP,
                settleArrearsFirst = true,
            ),
        )
        val afterGrantExec =
            idempotency.execute(tenantId, retryKey, "POST:/v1/reservations", retryHash) {
                val res =
                    ledger.reserve(
                        ReserveCommand(
                            tenantId = tenantId,
                            customerId = customerId,
                            feature = "img.gen",
                            idemKey = retryKey,
                            quantity = 1L,
                            unitPrice = price.creditsOrUnitPrice,
                            priceFrom = price.effectiveFrom,
                        ),
                    )
                IdempotentResponse(201, """{"reservation_id":"${res.reservationId}"}""")
            }
        assertTrue(!afterGrantExec.replayed, "Key rolled back on 402 must execute cleanly after top-up")

        val reservationCount =
            jdbc
                .sql("SELECT COUNT(*) FROM reservation WHERE tenant_id = :t")
                .param("t", tenantId)
                .query(Long::class.java)
                .single()
        assertEquals(uniqueRequests.toLong() + 1L, reservationCount)
        assertEquals(emptyList(), invariants.checkAll(), "All invariants must pass after S2 idempotency storm")
    }

    @Test
    fun `partial commit releases latest-expiring lot first and lazy expiry blocks expired lots`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_fifo"
        val now = Instant.now()

        val lotSoon =
            ledger.grant(
                GrantCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    amount = LedgerAmount(6_000L), // 6 credits, expires sooner
                    paidMinor = 60L,
                    expiresAt = now.plus(1, ChronoUnit.HOURS),
                    sourceType = LotSourceType.SUBSCRIPTION,
                    settleArrearsFirst = true,
                ),
            )
        val lotLater =
            ledger.grant(
                GrantCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    amount = LedgerAmount(10_000L), // 10 credits, expires later
                    paidMinor = 100L,
                    expiresAt = now.plus(30, ChronoUnit.DAYS),
                    sourceType = LotSourceType.TOPUP,
                    settleArrearsFirst = true,
                ),
            )

        val res =
            ledger.reserve(
                ReserveCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    feature = "doc.summary",
                    idemKey = "fifo_res_1",
                    quantity = 10L,
                    unitPrice = LedgerAmount(1_000L), // 1 credit per unit => holds 6 from lotSoon + 4 from lotLater
                    priceFrom = now.minus(1, ChronoUnit.MINUTES),
                ),
            )

        val commit = ledger.commit(CommitCommand(tenantId, res.reservationId, quantityActual = 7L))
        assertEquals(LedgerAmount(7_000L), commit.committedAmount)
        assertEquals(LedgerAmount(3_000L), commit.releasedAmount)
        assertEquals(70L, commit.recognizedMinor)

        // All 6 from lotSoon must be consumed; 3 released credits must return to lotLater (leaving 9 available)
        val lotSoonAvail =
            jdbc
                .sql("SELECT available FROM ledger_lot WHERE id = :id")
                .param("id", lotSoon.lotId)
                .query(Long::class.java)
                .single()
        val lotLaterAvail =
            jdbc
                .sql("SELECT available FROM ledger_lot WHERE id = :id")
                .param("id", lotLater.lotId)
                .query(Long::class.java)
                .single()
        assertEquals(0L, lotSoonAvail, "Soon-to-expire lot must be fully consumed first")
        assertEquals(9_000L, lotLaterAvail, "Released credits must return to latest-expiring lot")

        // Grant an already-expired lot and verify lazy expiry rejects spending it
        val expiredUser = "user_expired"
        ledger.grant(
            GrantCommand(
                tenantId = tenantId,
                customerId = expiredUser,
                amount = LedgerAmount(100_000L),
                paidMinor = 1_000L,
                expiresAt = now.minus(5, ChronoUnit.SECONDS),
                sourceType = LotSourceType.PROMO,
                settleArrearsFirst = true,
            ),
        )
        assertFailsWith<InsufficientBalanceException> {
            ledger.reserve(
                ReserveCommand(
                    tenantId = tenantId,
                    customerId = expiredUser,
                    feature = "doc.summary",
                    idemKey = "expired_attempt_1",
                    quantity = 1L,
                    unitPrice = LedgerAmount(10_000L),
                    priceFrom = now.minus(1, ChronoUnit.MINUTES),
                ),
            )
        }
        assertEquals(emptyList(), invariants.checkAll())
    }

    @Test
    fun `database triggers enforce double-entry zero sum and journal immutability`() {
        val tenantId = UuidV7.generate()
        val grant =
            ledger.grant(
                GrantCommand(
                    tenantId = tenantId,
                    customerId = "user_trg",
                    amount = LedgerAmount(10_000L),
                    paidMinor = 100L,
                    sourceType = LotSourceType.TOPUP,
                    settleArrearsFirst = true,
                ),
            )

        // Attempt to mutate journal_entry -> must be rejected by immutability trigger
        assertFailsWith<DataAccessException> {
            jdbc
                .sql("UPDATE journal_entry SET amount = amount + 1 WHERE txn_id = :txnId")
                .param("txnId", grant.txnId)
                .update()
        }
        assertFailsWith<DataAccessException> {
            jdbc
                .sql("DELETE FROM journal_entry WHERE txn_id = :txnId")
                .param("txnId", grant.txnId)
                .update()
        }

        // Attempt to commit an unbalanced transaction -> must be rejected at COMMIT by deferred trigger
        val walletId =
            jdbc
                .sql(
                    "SELECT id FROM account WHERE tenant_id = :t AND kind = 'WALLET' AND owner_ref = 'user_trg'",
                ).param("t", tenantId)
                .query(Long::class.java)
                .single()

        assertFailsWith<Exception> {
            TransactionTemplate(txManager).executeWithoutResult {
                val badTxnId = UuidV7.generate()
                jdbc
                    .sql(
                        "INSERT INTO journal_txn (id, tenant_id, type) VALUES (:id, :t, 'ADJUST')",
                    ).param("id", badTxnId)
                    .param("t", tenantId)
                    .update()
                jdbc
                    .sql(
                        "INSERT INTO journal_entry (txn_id, account_id, amount) VALUES (:txn, :acc, 500)",
                    ).param("txn", badTxnId)
                    .param("acc", walletId)
                    .update()
            }
        }
        assertEquals(emptyList(), invariants.checkAll())
    }
}
