package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import com.hantolly.core.UuidV7
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/**
 * Phase 1 Core orchestrator: Metering -> Pricing Rules -> LLM Cost (USD) -> Margin.
 *
 * Guarantees exact-once request recording under READ COMMITTED via [IdempotencyGuard]
 * plus database-level UNIQUE (tenant_id, idempotency_key) enforcement.
 */
class MeteringService(
    jdbc: JdbcClient,
    transactionManager: PlatformTransactionManager,
    val pricingRules: PricingRuleRepository = PricingRuleRepository(jdbc),
    val modelPrices: ModelPriceBookRepository = ModelPriceBookRepository(jdbc),
    val planCustomers: PlanCustomerRepository = PlanCustomerRepository(jdbc),
    val marginQueries: MarginQueryRepository = MarginQueryRepository(jdbc),
    val displayExchangeRates: DisplayExchangeRateRepository = DisplayExchangeRateRepository(jdbc),
    private val idempotencyGuard: IdempotencyGuard = IdempotencyGuard(jdbc, transactionManager),
) {
    private val usageRepo = UsageMeteringRepository(jdbc)

    private val readCommittedTx =
        TransactionTemplate(transactionManager).apply {
            isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRED
        }

    fun upsertPlan(
        tenantId: UUID,
        plan: PlanConfig,
    ): PlanConfig = planCustomers.upsertPlan(tenantId, plan)

    fun upsertPricingRule(
        tenantId: UUID,
        rule: PricingRuleVersion,
    ): PricingRuleVersion = pricingRules.upsert(tenantId, rule)

    fun upsertModelPrice(
        tenantId: UUID,
        price: ModelPriceVersion,
    ): ModelPriceVersion = modelPrices.upsert(tenantId, price)

    fun upsertCustomer(
        tenantId: UUID,
        customer: CustomerConfig,
    ): CustomerConfig = planCustomers.upsertCustomer(tenantId, customer)

    fun rate(cmd: RateCommand): RateResult {
        val effectiveAt = cmd.occurredAt ?: usageRepo.currentTimestamp()
        val rule = pricingRules.findEffective(cmd.tenantId, cmd.feature, effectiveAt)
        val evaluated = evaluateNodes(cmd.tenantId, rule, cmd.quantity, cmd.usage, effectiveAt)
        return RateResult(
            feature = cmd.feature,
            ruleType = rule.ruleType,
            ratedCredits = evaluated.totalCredits,
            priceEffectiveFrom = rule.effectiveFrom,
            totalCostUsd = evaluated.totalCostUsd,
            unpricedCalls = evaluated.unpricedCalls,
            nodes = evaluated.nodes,
        )
    }

    fun recordUsage(cmd: RecordUsageCommand): RecordUsageResult {
        val requestHash = IdempotencyHasher.sha256(MeteringJson.toJson(cmd.toCanonicalHashPayload()))
        val execution =
            idempotencyGuard.execute(
                tenantId = cmd.tenantId,
                key = cmd.idempotencyKey,
                endpoint = ENDPOINT_USAGE,
                requestHash = requestHash,
            ) {
                val persisted = persistUsageInActiveTx(cmd)
                IdempotentResponse(
                    httpStatus = 200,
                    bodyJson = MeteringJson.toJson(persisted),
                )
            }

        val parsed = MeteringJson.fromJson<StoredUsageResult>(execution.response.bodyJson)
        return parsed.toResult(replayed = execution.replayed)
    }

    fun recordLlmUsageBatch(
        tenantId: UUID,
        events: List<LlmUsageEventInput>,
    ): LlmUsageBatchResult {
        if (events.isEmpty()) {
            return LlmUsageBatchResult(accepted = 0, duplicates = 0, totalCostUsd = UsdMicros.ZERO, unpricedCalls = 0)
        }
        return readCommittedTx.execute {
            val now = usageRepo.currentTimestamp()
            var accepted = 0
            var duplicates = 0
            var totalCost = UsdMicros.ZERO
            var unpriced = 0

            for (event in events) {
                val occurredAt = event.occurredAt ?: now
                val catalogPrice =
                    if (event.reportedCostUsd == null) {
                        modelPrices.findEffectiveOrNull(tenantId, event.model, occurredAt)
                    } else {
                        null
                    }
                val cost =
                    CostCalculator.calculate(
                        inputTokens = event.inputTokens,
                        outputTokens = event.outputTokens,
                        cacheReadTokens = event.cacheReadTokens,
                        cacheWriteTokens = event.cacheWriteTokens,
                        reportedCostUsd = event.reportedCostUsd,
                        catalogPrice = catalogPrice,
                    )

                val inserted =
                    usageRepo.insertLlmUsageIgnoreDuplicate(
                        LlmUsageInsertRow(
                            tenantId = tenantId,
                            sourceEventId = event.sourceEventId,
                            usageEventId = null,
                            requestId = event.requestId,
                            customerId = event.customerId,
                            memberId = event.memberId,
                            feature = event.feature,
                            node = event.node,
                            tagsJson = MeteringJson.toJson(event.tags.toSortedMap()),
                            model = event.model,
                            inputTokens = event.inputTokens,
                            outputTokens = event.outputTokens,
                            cacheReadTokens = event.cacheReadTokens,
                            cacheWriteTokens = event.cacheWriteTokens,
                            ratedCreditsMicros = 0L,
                            modelPriceEffectiveFrom = cost.modelPriceEffectiveFrom,
                            costUsd = cost.costUsd,
                            costSource = cost.costSource,
                            occurredAt = occurredAt,
                        ),
                    )
                if (inserted) {
                    accepted++
                    totalCost += cost.costUsd
                    if (cost.costSource == CostSource.UNPRICED) unpriced++
                } else {
                    duplicates++
                }
            }

            LlmUsageBatchResult(
                accepted = accepted,
                duplicates = duplicates,
                totalCostUsd = totalCost,
                unpricedCalls = unpriced,
            )
        }
    }

    fun recordRevenueEventBatch(
        tenantId: UUID,
        events: List<RevenueEventInput>,
    ): RevenueEventBatchResult {
        if (events.isEmpty()) {
            return RevenueEventBatchResult(accepted = 0, duplicates = 0)
        }
        return readCommittedTx.execute {
            var accepted = 0
            var duplicates = 0
            for (event in events) {
                if (usageRepo.insertRevenueEventIgnoreDuplicate(tenantId, event)) {
                    accepted++
                } else {
                    duplicates++
                }
            }
            RevenueEventBatchResult(accepted = accepted, duplicates = duplicates)
        }
    }

    fun upsertDisplayExchangeRate(
        tenantId: UUID,
        rate: DisplayExchangeRate,
    ): DisplayExchangeRate = displayExchangeRates.upsert(tenantId, rate)

    fun queryMargin(query: MarginQuery): MarginReport =
        MarginReport(
            rows = marginQueries.query(query),
            displayExchangeRates = displayExchangeRates.findApplicable(query.tenantId, query.from, query.to),
        )

    private fun persistUsageInActiveTx(cmd: RecordUsageCommand): StoredUsageResult {
        val occurredAt = cmd.occurredAt ?: usageRepo.currentTimestamp()
        val rule = pricingRules.findEffective(cmd.tenantId, cmd.feature, occurredAt)
        val evaluated = evaluateNodes(cmd.tenantId, rule, cmd.quantity, cmd.usage, occurredAt)
        val plan = planCustomers.findPlanForCustomer(cmd.tenantId, cmd.customerId)
        val estRevenueMinor = RatingEngine.estimateRevenueMinor(evaluated.totalCredits, plan)

        val usageEventId = UuidV7.generate()
        val tagsJson = MeteringJson.toJson(cmd.tags.toSortedMap())

        usageRepo.insertUsageEvent(
            UsageEventInsertRow(
                id = usageEventId,
                tenantId = cmd.tenantId,
                idempotencyKey = cmd.idempotencyKey,
                requestId = cmd.requestId,
                customerId = cmd.customerId,
                feature = cmd.feature,
                memberId = cmd.memberId,
                tagsJson = tagsJson,
                quantity = cmd.quantity,
                priceRuleType = rule.ruleType,
                priceEffectiveFrom = rule.effectiveFrom,
                ratedCreditsMicros = evaluated.totalCredits.micros,
                estRevenueMinor = estRevenueMinor,
                totalCostUsd = evaluated.totalCostUsd,
                unpricedCalls = evaluated.unpricedCalls,
                occurredAt = occurredAt,
            ),
        )

        evaluated.nodes.forEachIndexed { idx, node ->
            usageRepo.insertLlmUsageIgnoreDuplicate(
                LlmUsageInsertRow(
                    tenantId = cmd.tenantId,
                    sourceEventId = "${cmd.idempotencyKey}:$idx",
                    usageEventId = usageEventId,
                    requestId = cmd.requestId,
                    customerId = cmd.customerId,
                    memberId = cmd.memberId,
                    feature = cmd.feature,
                    node = node.node,
                    tagsJson = tagsJson,
                    model = node.model,
                    inputTokens = node.inputTokens,
                    outputTokens = node.outputTokens,
                    cacheReadTokens = node.cacheReadTokens,
                    cacheWriteTokens = node.cacheWriteTokens,
                    ratedCreditsMicros = node.ratedCredits.micros,
                    modelPriceEffectiveFrom = node.modelPriceEffectiveFrom,
                    costUsd = node.costUsd,
                    costSource = node.costSource,
                    occurredAt = occurredAt,
                ),
            )
        }

        return StoredUsageResult.from(
            usageEventId = usageEventId,
            requestId = cmd.requestId,
            feature = cmd.feature,
            ruleType = rule.ruleType,
            ratedCreditsMicros = evaluated.totalCredits.micros,
            priceEffectiveFrom = rule.effectiveFrom,
            estRevenueMinor = estRevenueMinor,
            totalCostUsd = evaluated.totalCostUsd,
            unpricedCalls = evaluated.unpricedCalls,
            nodes = evaluated.nodes,
        )
    }

    private fun evaluateNodes(
        tenantId: UUID,
        rule: PricingRuleVersion,
        quantity: Long?,
        nodes: List<UsageNodeInput>,
        effectiveAt: Instant,
    ): EvaluatedNodes {
        val rating = RatingEngine.rate(rule, quantity, nodes)
        val priceCache = mutableMapOf<String, ModelPriceVersion?>()

        var totalCost = UsdMicros.ZERO
        var unpriced = 0
        val ratedNodes =
            nodes.mapIndexed { idx, input ->
                val catalogPrice =
                    if (input.reportedCostUsd == null) {
                        priceCache.getOrPut(input.model) {
                            modelPrices.findEffectiveOrNull(tenantId, input.model, effectiveAt)
                        }
                    } else {
                        null
                    }
                val cost = CostCalculator.calculate(input, catalogPrice)
                totalCost += cost.costUsd
                if (cost.costSource == CostSource.UNPRICED) unpriced++

                RatedNode(
                    node = input.node,
                    model = input.model,
                    inputTokens = input.inputTokens,
                    outputTokens = input.outputTokens,
                    cacheReadTokens = input.cacheReadTokens,
                    cacheWriteTokens = input.cacheWriteTokens,
                    ratedCredits = rating.nodeCredits[idx],
                    costUsd = cost.costUsd,
                    costSource = cost.costSource,
                    modelPriceEffectiveFrom = cost.modelPriceEffectiveFrom,
                )
            }

        return EvaluatedNodes(
            totalCredits = rating.totalCredits,
            totalCostUsd = totalCost,
            unpricedCalls = unpriced,
            nodes = ratedNodes,
        )
    }

    private data class EvaluatedNodes(
        val totalCredits: LedgerAmount,
        val totalCostUsd: UsdMicros,
        val unpricedCalls: Int,
        val nodes: List<RatedNode>,
    )

    private fun RecordUsageCommand.toCanonicalHashPayload(): Map<String, Any?> =
        mapOf(
            "customerId" to customerId,
            "feature" to feature,
            "requestId" to requestId,
            "memberId" to memberId,
            "tags" to tags.toSortedMap(),
            "quantity" to quantity,
            // The request hash is persisted, so its JSON shape is spelled out here instead of following model classes.
            "usage" to
                usage.map {
                    linkedMapOf(
                        "node" to it.node,
                        "model" to it.model,
                        "inputTokens" to it.inputTokens,
                        "outputTokens" to it.outputTokens,
                        "cacheReadTokens" to it.cacheReadTokens,
                        "cacheWriteTokens" to it.cacheWriteTokens,
                        "reportedCostUsdMicros" to it.reportedCostUsd?.micros,
                    )
                },
            "occurredAt" to occurredAt?.toString(),
        )

    private data class StoredRatedNode(
        val node: String?,
        val model: String,
        val inputTokens: Long,
        val outputTokens: Long,
        val cacheReadTokens: Long,
        val cacheWriteTokens: Long,
        val ratedCreditsMicros: Long,
        val costUsdMicros: Long,
        val costSource: CostSource,
        val modelPriceEffectiveFrom: Instant?,
    ) {
        fun toRatedNode(): RatedNode =
            RatedNode(
                node = node,
                model = model,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                cacheReadTokens = cacheReadTokens,
                cacheWriteTokens = cacheWriteTokens,
                ratedCredits = LedgerAmount(ratedCreditsMicros),
                costUsd = UsdMicros(costUsdMicros),
                costSource = costSource,
                modelPriceEffectiveFrom = modelPriceEffectiveFrom,
            )
    }

    private data class StoredUsageResult(
        val usageEventId: UUID,
        val requestId: String?,
        val feature: String,
        val ruleType: PricingRuleType,
        val ratedCreditsMicros: Long,
        val priceEffectiveFrom: Instant,
        val estRevenueMinor: Long,
        val totalCostUsdMicros: Long,
        val unpricedCalls: Int,
        val nodes: List<StoredRatedNode>,
    ) {
        fun toResult(replayed: Boolean): RecordUsageResult =
            RecordUsageResult(
                usageEventId = usageEventId,
                requestId = requestId,
                feature = feature,
                ruleType = ruleType,
                ratedCredits = LedgerAmount(ratedCreditsMicros),
                priceEffectiveFrom = priceEffectiveFrom,
                estRevenueMinor = estRevenueMinor,
                totalCostUsd = UsdMicros(totalCostUsdMicros),
                unpricedCalls = unpricedCalls,
                nodes = nodes.map { it.toRatedNode() },
                replayed = replayed,
            )

        companion object {
            fun from(
                usageEventId: UUID,
                requestId: String?,
                feature: String,
                ruleType: PricingRuleType,
                ratedCreditsMicros: Long,
                priceEffectiveFrom: Instant,
                estRevenueMinor: Long,
                totalCostUsd: UsdMicros,
                unpricedCalls: Int,
                nodes: List<RatedNode>,
            ): StoredUsageResult =
                StoredUsageResult(
                    usageEventId = usageEventId,
                    requestId = requestId,
                    feature = feature,
                    ruleType = ruleType,
                    ratedCreditsMicros = ratedCreditsMicros,
                    priceEffectiveFrom = priceEffectiveFrom,
                    estRevenueMinor = estRevenueMinor,
                    totalCostUsdMicros = totalCostUsd.micros,
                    unpricedCalls = unpricedCalls,
                    nodes =
                        nodes.map {
                            StoredRatedNode(
                                node = it.node,
                                model = it.model,
                                inputTokens = it.inputTokens,
                                outputTokens = it.outputTokens,
                                cacheReadTokens = it.cacheReadTokens,
                                cacheWriteTokens = it.cacheWriteTokens,
                                ratedCreditsMicros = it.ratedCredits.micros,
                                costUsdMicros = it.costUsd.micros,
                                costSource = it.costSource,
                                modelPriceEffectiveFrom = it.modelPriceEffectiveFrom,
                            )
                        },
                )
        }
    }

    companion object {
        private const val ENDPOINT_USAGE: String = "POST /api/v1/usage"
    }
}
