package com.hantolly.proof

import com.hantolly.core.LedgerAmount
import com.hantolly.core.UuidV7
import com.hantolly.ledger.AdjustCommand
import com.hantolly.ledger.CommitCommand
import com.hantolly.ledger.DebitCommand
import com.hantolly.ledger.GrantCommand
import com.hantolly.ledger.InsufficientBalanceException
import com.hantolly.ledger.LedgerEngine
import com.hantolly.ledger.LotSourceType
import com.hantolly.ledger.ManualSettlementCommand
import com.hantolly.ledger.OverrunPolicy
import com.hantolly.ledger.PaymentAlreadySettledException
import com.hantolly.ledger.ReleaseCommand
import com.hantolly.ledger.ReserveCommand
import com.hantolly.ledger.SettlementExceedsArrearsException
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
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Proves the ADR-0008 ledger rules: Shortfall Policy limit, Overrun Policy, commits beyond the
 * reservation, and Arrears settled only by paid Grants under next-Grant offset.
 */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LedgerProofOverrunTest {
    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("hantolly_proof_overrun")
                .withUsername("hantolly")
                .withPassword("hantolly")
    }

    private lateinit var dataSource: HikariDataSource
    private lateinit var jdbc: JdbcClient
    private lateinit var ledger: LedgerEngine
    private lateinit var invariants: InvariantChecker

    @BeforeAll
    fun setUp() {
        dataSource =
            HikariDataSource(
                HikariConfig().apply {
                    jdbcUrl = postgres.jdbcUrl
                    username = postgres.username
                    password = postgres.password
                    maximumPoolSize = 8
                },
            )
        Flyway
            .configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate()
        jdbc = JdbcClient.create(dataSource)
        ledger = LedgerEngine(transactionAwareDsl(dataSource), DataSourceTransactionManager(dataSource))
        invariants = InvariantChecker(jdbc)
    }

    @AfterAll
    fun tearDown() {
        dataSource.close()
    }

    @Test
    fun `block policy writes off the overrun of finished work instead of failing`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_block"
        grant(tenantId, customerId, units = 5, paidMinor = 50)

        // The request already ran (request-end debit): 8 units used with 5 in the wallet
        val debit = ledger.debit(debit(tenantId, customerId, units = 8))

        assertEquals(LedgerAmount(5_000L), debit.debitedFromWallet)
        assertEquals(LedgerAmount.ZERO, debit.addedToArrears)
        assertEquals(LedgerAmount(3_000L), debit.uncollected)
        assertEquals(LedgerAmount.ZERO, debit.walletBalance)
        assertEquals(LedgerAmount.ZERO, debit.arrearsBalance)
        assertEquals(3_000L, uncollectedSum(tenantId, customerId))
        assertEquals(emptyList(), invariants.checkAll())
    }

    @Test
    fun `shortfall limit covers first, then the overrun policy keeps the rest as arrears`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_allow"
        grant(tenantId, customerId, units = 2, paidMinor = 20)

        // 10 used: 2 wallet + 4 shortfall (limit 4) + 4 overrun kept
        val first =
            ledger.debit(
                debit(tenantId, customerId, units = 10, limit = 4, overrun = OverrunPolicy.KEEP_AS_ARREARS),
            )
        assertEquals(LedgerAmount(2_000L), first.debitedFromWallet)
        assertEquals(LedgerAmount(8_000L), first.addedToArrears)
        assertEquals(LedgerAmount.ZERO, first.uncollected)
        assertEquals(mapOf("SHORTFALL" to 4_000L, "OVERRUN" to 4_000L), openArrearsByReason(tenantId, customerId))

        // Limit already used up by shortfall + overrun: the next 3 units are all overrun
        val second =
            ledger.debit(
                debit(tenantId, customerId, units = 3, limit = 4, overrun = OverrunPolicy.KEEP_AS_ARREARS),
            )
        assertEquals(LedgerAmount(-11_000L), second.arrearsBalance)
        assertEquals(mapOf("SHORTFALL" to 4_000L, "OVERRUN" to 7_000L), openArrearsByReason(tenantId, customerId))

        // Outage arrears never consume the shortfall limit
        val offline = ledger.debit(debit(tenantId, customerId, units = 2).copy(offline = true))
        assertEquals(LedgerAmount(2_000L), offline.addedToArrears)
        assertEquals(2_000L, openArrearsByReason(tenantId, customerId)["OUTAGE"])
        assertEquals(emptyList(), invariants.checkAll())
    }

    @Test
    fun `commit beyond the reservation charges wallet then follows the overrun policy`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_commit"
        grant(tenantId, customerId, units = 10, paidMinor = 100)

        val reservation =
            ledger.reserve(
                ReserveCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    feature = "report.generate",
                    idemKey = "res_${UUID.randomUUID()}",
                    quantity = 5L,
                    unitPrice = LedgerAmount(1_000L),
                    priceFrom = Instant.now(),
                ),
            )

        // Reserved 5, actually used 12: 5 from hold, 5 from the remaining wallet, 2 written off
        val commit =
            ledger.commit(
                CommitCommand(tenantId = tenantId, reservationId = reservation.reservationId, quantityActual = 12L),
            )
        assertEquals(LedgerAmount(10_000L), commit.committedAmount)
        assertEquals(LedgerAmount(5_000L), commit.overflowFromWallet)
        assertEquals(LedgerAmount(2_000L), commit.uncollected)
        assertEquals(LedgerAmount.ZERO, commit.walletBalance)
        assertEquals(100L, commit.recognizedMinor) // the whole paid lot is now consumed
        assertEquals(2_000L, uncollectedSum(tenantId, customerId))
        assertEquals(emptyList(), invariants.checkAll())
    }

    @Test
    fun `only paid grants under next-grant offset settle arrears`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_settle"
        ledger.debit(debit(tenantId, customerId, units = 5, limit = 10))

        // Promotion (free lot): the customer keeps the gift, arrears stay
        val promo = grant(tenantId, customerId, units = 3, paidMinor = 0, source = LotSourceType.PROMO)
        assertEquals(LedgerAmount.ZERO, promo.settledArrears)
        assertEquals(LedgerAmount(3_000L), promo.walletBalance)
        assertEquals(LedgerAmount(-5_000L), promo.arrearsBalance)

        // Period-billed customer: even a paid grant leaves arrears for the invoice
        val periodBilled = grant(tenantId, customerId, units = 4, paidMinor = 40, settleArrearsFirst = false)
        assertEquals(LedgerAmount.ZERO, periodBilled.settledArrears)
        assertEquals(LedgerAmount(-5_000L), periodBilled.arrearsBalance)

        // Next-grant offset with a paid lot: arrears are settled first
        val paid = grant(tenantId, customerId, units = 6, paidMinor = 60)
        assertEquals(LedgerAmount(5_000L), paid.settledArrears)
        assertEquals(LedgerAmount.ZERO, paid.arrearsBalance)
        assertEquals(LedgerAmount(8_000L), paid.walletBalance) // 3 promo + 4 period + 1 left of 6
        assertEquals(emptyList(), invariants.checkAll())
    }

    @Test
    fun `reserve holds arrears within the shortfall limit and releases unused arrears first`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_reserve_limit"
        grant(tenantId, customerId, units = 3, paidMinor = 30)

        // 10 needed with 3 in the wallet: 7 held from Arrears under a limit of 20
        val res = reserve(tenantId, customerId, units = 10, limit = 20)
        assertEquals(LedgerAmount(7_000L), res.arrearsHeld)
        assertEquals(LedgerAmount.ZERO, res.walletBalance)
        assertEquals(LedgerAmount(-7_000L), res.arrearsBalance)
        assertEquals(emptyList(), invariants.checkAll())

        // Only 6 used: 3 from lots, 3 from held Arrears; the other 4 held Arrears are released
        val commit = ledger.commit(CommitCommand(tenantId = tenantId, reservationId = res.reservationId, quantityActual = 6L))
        assertEquals(LedgerAmount(6_000L), commit.committedAmount)
        assertEquals(LedgerAmount(3_000L), commit.addedToArrears)
        assertEquals(LedgerAmount(-3_000L), commit.arrearsBalance)
        assertEquals(mapOf("SHORTFALL" to 3_000L), openArrearsByReason(tenantId, customerId))
        assertEquals(emptyList(), invariants.checkAll())

        // 3 already owed + 10 more needed > limit 5: new work is blocked
        assertFailsWith<InsufficientBalanceException> { reserve(tenantId, customerId, units = 10, limit = 5) }

        // A released reservation hands its held Arrears back
        val held = reserve(tenantId, customerId, units = 5, limit = 20)
        assertEquals(LedgerAmount(-8_000L), held.arrearsBalance)
        ledger.release(ReleaseCommand(tenantId = tenantId, reservationId = held.reservationId))
        assertEquals(LedgerAmount(-3_000L), ledger.getBalance(tenantId, customerId).arrears)
        assertEquals(emptyList(), invariants.checkAll())
    }

    @Test
    fun `manual settlement pays arrears once per payment and adjustments never do`() {
        val tenantId = UuidV7.generate()
        val customerId = "user_manual"
        ledger.debit(debit(tenantId, customerId, units = 5, limit = 10))

        // A paid manual adjustment adds units but leaves the debt alone
        val adjusted =
            ledger.adjust(
                AdjustCommand(
                    tenantId = tenantId,
                    customerId = customerId,
                    delta = LedgerAmount(2_000L),
                    paidMinor = 20L,
                    actor = "ops",
                    reason = "goodwill",
                ),
            )
        assertEquals(LedgerAmount(-5_000L), adjusted.arrearsBalance)

        assertFailsWith<SettlementExceedsArrearsException> { settle(tenantId, customerId, units = 6, ref = "wire_too_much") }

        val settled = settle(tenantId, customerId, units = 5, ref = "wire_001")
        assertEquals(LedgerAmount(5_000L), settled.settledArrears)
        assertEquals(LedgerAmount.ZERO, settled.arrearsBalance)
        assertEquals(LedgerAmount(2_000L), ledger.getBalance(tenantId, customerId).wallet) // only the adjustment remains

        // The same bank transfer cannot settle twice (I10c)
        ledger.debit(debit(tenantId, customerId, units = 4, limit = 10))
        assertFailsWith<PaymentAlreadySettledException> { settle(tenantId, customerId, units = 2, ref = "wire_001") }
        assertEquals(emptyList(), invariants.checkAll())
    }

    private fun reserve(
        tenantId: UUID,
        customerId: String,
        units: Long,
        limit: Long,
    ) = ledger.reserve(
        ReserveCommand(
            tenantId = tenantId,
            customerId = customerId,
            feature = "report.generate",
            idemKey = "res_${UUID.randomUUID()}",
            quantity = units,
            unitPrice = LedgerAmount(1_000L),
            priceFrom = Instant.now(),
            shortfallLimit = LedgerAmount(limit * 1_000L),
        ),
    )

    private fun settle(
        tenantId: UUID,
        customerId: String,
        units: Long,
        ref: String,
    ) = ledger.settleManually(
        ManualSettlementCommand(
            tenantId = tenantId,
            customerId = customerId,
            amount = LedgerAmount(units * 1_000L),
            paidMinor = units * 1_200L,
            paymentRef = ref,
            actor = "ops",
        ),
    )

    private fun grant(
        tenantId: UUID,
        customerId: String,
        units: Long,
        paidMinor: Long,
        source: LotSourceType = LotSourceType.TOPUP,
        settleArrearsFirst: Boolean = true,
    ) = ledger.grant(
        GrantCommand(
            tenantId = tenantId,
            customerId = customerId,
            amount = LedgerAmount(units * 1_000L),
            paidMinor = paidMinor,
            sourceType = source,
            settleArrearsFirst = settleArrearsFirst,
        ),
    )

    private fun debit(
        tenantId: UUID,
        customerId: String,
        units: Long,
        limit: Long = 0L,
        overrun: OverrunPolicy = OverrunPolicy.WRITE_OFF,
    ) = DebitCommand(
        tenantId = tenantId,
        customerId = customerId,
        feature = "doc.summary",
        quantity = units,
        unitPrice = LedgerAmount(1_000L),
        shortfallLimit = LedgerAmount(limit * 1_000L),
        overrunPolicy = overrun,
    )

    private fun uncollectedSum(
        tenantId: UUID,
        customerId: String,
    ): Long =
        jdbc
            .sql("SELECT COALESCE(SUM(amount), 0) FROM uncollected_usage WHERE tenant_id = :t AND customer_id = :c")
            .param("t", tenantId)
            .param("c", customerId)
            .query(Long::class.java)
            .single()

    private fun openArrearsByReason(
        tenantId: UUID,
        customerId: String,
    ): Map<String, Long> =
        jdbc
            .sql(
                """
                SELECT reason, SUM(amount - settled) AS owed
                  FROM arrears_item
                 WHERE tenant_id = :t AND customer_id = :c AND settled < amount
                 GROUP BY reason
                """.trimIndent(),
            ).param("t", tenantId)
            .param("c", customerId)
            .query { rs, _ -> rs.getString("reason") to rs.getLong("owed") }
            .list()
            .toMap()
}
