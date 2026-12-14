package com.hantolly.proof

import com.hantolly.core.LedgerAmount
import com.hantolly.core.UuidV7
import com.hantolly.metering.IdempotencyConflictException
import com.hantolly.metering.MeteringService
import com.hantolly.metering.ModelPriceVersion
import com.hantolly.metering.PlanConfig
import com.hantolly.metering.PricingRuleType
import com.hantolly.metering.PricingRuleVersion
import com.hantolly.metering.RecordUsageCommand
import com.hantolly.metering.TokenCreditRate
import com.hantolly.metering.UsageNodeInput
import com.hantolly.metering.UsdMicros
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
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MeteringProofS10S11Test {
    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer =
            PostgreSQLContainer("postgres:18-alpine")
                .withDatabaseName("hantolly_proof_p1")
                .withUsername("hantolly")
                .withPassword("hantolly")
    }

    private lateinit var dataSource: HikariDataSource
    private lateinit var jdbc: JdbcClient
    private lateinit var metering: MeteringService
    private lateinit var invariants: MeteringInvariantChecker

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
        val txManager = DataSourceTransactionManager(dataSource)
        val dsl = transactionAwareDsl(dataSource)
        metering = MeteringService(dsl, txManager)
        invariants = MeteringInvariantChecker(jdbc, dsl)
    }

    @AfterAll
    fun tearDown() {
        dataSource.close()
    }

    @Test
    fun `S10 concurrent, retried, and out-of-order usage reports produce zero duplicates and zero drops (I11)`() {
        val tenantId = UuidV7.generate()
        val baseTime = Instant.parse("2027-02-01T00:00:00Z")
        val uniqueEvents = System.getProperty("hantolly.proof.s10.events", "400").toInt()
        val duplicatesPerEvent = 5

        metering.planCustomers.upsertPlan(
            tenantId,
            PlanConfig(code = "pro", unitAmountMinor = 20_000L, unitCredits = LedgerAmount(2_000L * LedgerAmount.SCALE)),
        )
        metering.pricingRules.upsert(
            tenantId,
            PricingRuleVersion(
                feature = "report.generate",
                ruleType = PricingRuleType.MODEL_TOKEN_RATES,
                creditsOrUnitPrice = LedgerAmount.ZERO,
                tokenRates =
                    mapOf(
                        "small-model" to TokenCreditRate(100_000_000L, 500_000_000L),
                        "large-model" to TokenCreditRate(500_000_000L, 4_000_000_000L),
                    ),
                effectiveFrom = baseTime.minus(1, ChronoUnit.DAYS),
            ),
        )
        metering.modelPrices.upsert(
            tenantId,
            ModelPriceVersion(
                model = "large-model",
                inputUsdPer1m = UsdMicros(3_000_000L),
                outputUsdPer1m = UsdMicros(15_000_000L),
                effectiveFrom = baseTime.minus(1, ChronoUnit.DAYS),
            ),
        )

        // Generate unique commands with out-of-order timestamps, then replicate 5x and shuffle
        val rng = Random(42)
        val commands =
            (1..uniqueEvents).map { idx ->
                val inputTok = 1_000L + (idx % 10) * 100L
                val outputTok = 200L + (idx % 5) * 50L
                RecordUsageCommand(
                    tenantId = tenantId,
                    idempotencyKey = "s10_idem_$idx",
                    customerId = "cust_${idx % 20}",
                    feature = "report.generate",
                    requestId = "s10_req_$idx",
                    memberId = "mem_${idx % 5}",
                    tags = mapOf("batch" to "s10"),
                    usage =
                        listOf(
                            UsageNodeInput(node = "planner", model = "small-model", inputTokens = inputTok, outputTokens = outputTok),
                            UsageNodeInput(
                                node = "writer",
                                model = "large-model",
                                inputTokens = inputTok * 2,
                                outputTokens = outputTok * 2,
                            ),
                        ),
                    occurredAt = baseTime.plusSeconds(rng.nextLong(0, 86_400)),
                )
            }

        val shuffledDeliveries =
            commands.flatMap { cmd -> List(duplicatesPerEvent) { cmd } }.shuffled(rng)

        val returnedIdsByKey = ConcurrentHashMap<String, MutableSet<UUID>>()
        val errors = mutableListOf<Throwable>()

        Executors.newVirtualThreadPerTaskExecutor().use { pool ->
            val futures =
                shuffledDeliveries.map { cmd ->
                    pool.submit {
                        try {
                            val res = metering.recordUsage(cmd)
                            returnedIdsByKey
                                .computeIfAbsent(cmd.idempotencyKey) { ConcurrentHashMap.newKeySet() }
                                .add(res.usageEventId)
                        } catch (e: Throwable) {
                            synchronized(errors) { errors += e }
                        }
                    }
                }
            futures.forEach { it.get() }
        }

        assertEquals(emptyList(), errors, "Zero unexpected errors allowed during S10 storm")
        assertEquals(uniqueEvents, returnedIdsByKey.size, "Zero drops allowed")
        assertTrue(
            returnedIdsByKey.values.all { it.size == 1 },
            "Every duplicate delivery for an idempotency key must return the exact same usageEventId",
        )

        // Conflicting payload on an existing idempotency key must raise 409 conflict
        assertFailsWith<IdempotencyConflictException> {
            metering.recordUsage(commands.first().copy(customerId = "tampered_customer"))
        }

        val storedEventCount =
            jdbc
                .sql("SELECT COUNT(*) FROM usage_event WHERE tenant_id = :t")
                .param("t", tenantId)
                .query(Long::class.java)
                .single()
        assertEquals(uniqueEvents.toLong(), storedEventCount, "Exactly one usage_event per unique idempotency key")

        val storedNodeCount =
            jdbc
                .sql("SELECT COUNT(*) FROM llm_usage WHERE tenant_id = :t")
                .param("t", tenantId)
                .query(Long::class.java)
                .single()
        assertEquals(uniqueEvents.toLong() * 2L, storedNodeCount)

        assertEquals(emptyList(), invariants.checkAll(), "I11 and I12 must hold with zero violations after S10")
    }

    @Test
    fun `S11 requests across price_book and model_price_book version boundaries recalculate with zero mismatches (I12)`() {
        val tenantId = UuidV7.generate()
        val t0 = Instant.parse("2027-03-01T00:00:00Z")
        val t1 = Instant.parse("2027-03-10T00:00:00Z")
        val t2 = Instant.parse("2027-03-20T00:00:00Z")

        // Feature evolves across all 3 rule types at t0 -> t1 -> t2
        metering.pricingRules.upsert(
            tenantId,
            PricingRuleVersion(
                feature = "ai.workflow",
                ruleType = PricingRuleType.FIXED_PER_REQUEST,
                creditsOrUnitPrice = LedgerAmount(10_000_000L), // 10 credits flat
                effectiveFrom = t0,
            ),
        )
        metering.pricingRules.upsert(
            tenantId,
            PricingRuleVersion(
                feature = "ai.workflow",
                ruleType = PricingRuleType.QUANTITY_X_UNIT,
                creditsOrUnitPrice = LedgerAmount(3_500_000L), // 3.5 credits per unit
                effectiveFrom = t1,
            ),
        )
        metering.pricingRules.upsert(
            tenantId,
            PricingRuleVersion(
                feature = "ai.workflow",
                ruleType = PricingRuleType.MODEL_TOKEN_RATES,
                creditsOrUnitPrice = LedgerAmount.ZERO,
                tokenRates =
                    mapOf(
                        "flagship" to TokenCreditRate(500_000_000L, 4_000_000_000L, 50_000_000L, 600_000_000L),
                    ),
                effectiveFrom = t2,
            ),
        )

        // Model provider price drops at t1 and changes again at t2
        metering.modelPrices.upsert(
            tenantId,
            ModelPriceVersion("flagship", UsdMicros(5_000_000L), UsdMicros(20_000_000L), UsdMicros(500_000L), UsdMicros(6_000_000L), t0),
        )
        metering.modelPrices.upsert(
            tenantId,
            ModelPriceVersion("flagship", UsdMicros(3_000_000L), UsdMicros(15_000_000L), UsdMicros(300_000L), UsdMicros(3_750_000L), t1),
        )
        metering.modelPrices.upsert(
            tenantId,
            ModelPriceVersion("flagship", UsdMicros(2_000_000L), UsdMicros(10_000_000L), UsdMicros(200_000L), UsdMicros(2_500_000L), t2),
        )

        // Send out-of-order requests right before, exactly at, and after each effective_from boundary
        val probePoints =
            listOf(
                Triple("s11_v2_after", t2.plusSeconds(1), PricingRuleType.MODEL_TOKEN_RATES),
                Triple("s11_v0_mid", t0.plus(3, ChronoUnit.DAYS), PricingRuleType.FIXED_PER_REQUEST),
                Triple("s11_v1_exact", t1, PricingRuleType.QUANTITY_X_UNIT),
                Triple("s11_v1_before_t2", t2.minusMillis(1), PricingRuleType.QUANTITY_X_UNIT),
                Triple("s11_v2_exact", t2, PricingRuleType.MODEL_TOKEN_RATES),
                Triple("s11_v0_exact", t0, PricingRuleType.FIXED_PER_REQUEST),
                Triple("s11_v0_before_t1", t1.minusMillis(1), PricingRuleType.FIXED_PER_REQUEST),
            )

        for ((key, occurredAt, expectedRule) in probePoints) {
            val res =
                metering.recordUsage(
                    RecordUsageCommand(
                        tenantId = tenantId,
                        idempotencyKey = key,
                        customerId = "cust_s11",
                        feature = "ai.workflow",
                        requestId = key,
                        quantity = 4L,
                        usage =
                            listOf(
                                UsageNodeInput(
                                    node = "main",
                                    model = "flagship",
                                    inputTokens = 10_000L,
                                    outputTokens = 2_000L,
                                    cacheReadTokens = 4_000L,
                                    cacheWriteTokens = 1_000L,
                                ),
                            ),
                        occurredAt = occurredAt,
                    ),
                )
            assertEquals(expectedRule, res.ruleType, "Wrong pricing rule version selected for $key at $occurredAt")

            when (expectedRule) {
                PricingRuleType.FIXED_PER_REQUEST -> {
                    assertEquals(LedgerAmount(10_000_000L), res.ratedCredits)
                    // 10k*5 + 2k*20 + 4k*0.5 + 1k*6 = 50_000 + 40_000 + 2_000 + 6_000 = 98_000 micro-USD
                    assertEquals(UsdMicros(98_000L), res.totalCostUsd)
                }

                PricingRuleType.QUANTITY_X_UNIT -> {
                    assertEquals(LedgerAmount(14_000_000L), res.ratedCredits) // 4 * 3.5 = 14
                    // 10k*3 + 2k*15 + 4k*0.3 + 1k*3.75 = 30_000 + 30_000 + 1_200 + 3_750 = 64_950 micro-USD
                    assertEquals(UsdMicros(64_950L), res.totalCostUsd)
                }

                PricingRuleType.MODEL_TOKEN_RATES -> {
                    // 10k*0.0005(5) + 2k*0.004(8) + 4k*0.00005(0.2) + 1k*0.0006(0.6) = 13.8 credits
                    assertEquals(LedgerAmount(13_800_000L), res.ratedCredits)
                    // 10k*2 + 2k*10 + 4k*0.2 + 1k*2.5 = 20_000 + 20_000 + 800 + 2_500 = 43_300 micro-USD
                    assertEquals(UsdMicros(43_300L), res.totalCostUsd)
                }
            }
        }

        // Now add a future version t3 to prove retroactive recalculation ignores newer versions
        metering.pricingRules.upsert(
            tenantId,
            PricingRuleVersion(
                feature = "ai.workflow",
                ruleType = PricingRuleType.FIXED_PER_REQUEST,
                creditsOrUnitPrice = LedgerAmount(999_000_000L),
                effectiveFrom = t2.plus(5, ChronoUnit.DAYS),
            ),
        )

        assertEquals(emptyList(), invariants.checkAll(), "I11 and I12 must pass with 0 mismatches across all boundaries")
    }
}
