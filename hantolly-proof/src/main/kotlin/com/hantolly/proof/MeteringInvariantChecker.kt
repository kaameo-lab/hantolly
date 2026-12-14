package com.hantolly.proof

import com.hantolly.metering.CostCalculator
import com.hantolly.metering.CostSource
import com.hantolly.metering.ModelPriceBookRepository
import com.hantolly.metering.PricingRuleRepository
import com.hantolly.metering.PricingRuleType
import com.hantolly.metering.RatingEngine
import com.hantolly.metering.UsageNodeInput
import com.hantolly.metering.UsdMicros
import org.jooq.DSLContext
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.util.UUID

/**
 * Verifies Phase 1 Core metering & rating invariants:
 * - I11: Exact-once recording per (tenant_id, idempotency_key) and event-to-node consistency.
 * - I12: Deterministic recalculation against pinned price_book & model_price_book versions yields 0 mismatches.
 */
class MeteringInvariantChecker(
    private val jdbc: JdbcClient,
    dsl: DSLContext,
) {
    // Invariant SQL stays hand-written; only the price lookups being re-applied reuse the production repositories
    private val pricingRules = PricingRuleRepository(dsl)
    private val modelPrices = ModelPriceBookRepository(dsl)

    fun checkAll(): List<InvariantViolation> = checkI11() + checkI12()

    fun checkI11(): List<InvariantViolation> {
        val violations = mutableListOf<InvariantViolation>()

        // Every completed POST /api/v1/usage idempotency record has exactly one matching usage_event
        val missingEvents =
            jdbc
                .sql(
                    """
                    SELECT ir.tenant_id, ir.key
                      FROM idempotency_record ir
                      LEFT JOIN usage_event ue
                        ON ue.tenant_id = ir.tenant_id AND ue.idempotency_key = ir.key
                     WHERE ir.endpoint = 'POST /api/v1/usage'
                       AND ir.http_status = 200
                       AND ue.id IS NULL
                    """.trimIndent(),
                ).query { rs, _ -> "${rs.getObject("tenant_id", UUID::class.java)}:${rs.getString("key")}" }
                .list()
        missingEvents.forEach {
            violations += InvariantViolation("I11_MISSING_USAGE_EVENT", 1L, "Completed idempotency_record has no usage_event: $it")
        }

        // Event totals match aggregated llm_usage rows
        val mismatchedRollups =
            jdbc
                .sql(
                    """
                    SELECT ue.id,
                           ue.price_rule_type,
                           ue.rated_credits,
                           ue.total_cost_usd_micro,
                           ue.unpriced_calls,
                           COALESCE(SUM(lu.rated_credits), 0)::bigint AS sum_node_credits,
                           COALESCE(SUM(lu.cost_usd_micro), 0)::bigint AS sum_node_cost,
                           COALESCE(SUM(CASE WHEN lu.cost_source = 'UNPRICED' THEN 1 ELSE 0 END), 0)::int AS sum_unpriced
                      FROM usage_event ue
                      LEFT JOIN llm_usage lu ON lu.usage_event_id = ue.id
                     GROUP BY ue.id
                    HAVING COALESCE(SUM(lu.cost_usd_micro), 0) <> ue.total_cost_usd_micro
                        OR COALESCE(SUM(CASE WHEN lu.cost_source = 'UNPRICED' THEN 1 ELSE 0 END), 0) <> ue.unpriced_calls
                        OR (ue.price_rule_type = 'MODEL_TOKEN_RATES' AND COALESCE(SUM(lu.rated_credits), 0) <> ue.rated_credits)
                    """.trimIndent(),
                ).query { rs, _ ->
                    "event=${rs.getObject("id", UUID::class.java)} rule=${rs.getString("price_rule_type")} " +
                        "credits=${rs.getLong("rated_credits")} vs nodes=${rs.getLong("sum_node_credits")}, " +
                        "cost=${rs.getLong("total_cost_usd_micro")} vs nodes=${rs.getLong("sum_node_cost")}, " +
                        "unpriced=${rs.getInt("unpriced_calls")} vs nodes=${rs.getInt("sum_unpriced")}"
                }.list()
        mismatchedRollups.forEach {
            violations += InvariantViolation("I11_ROLLUP_MISMATCH", 1L, "usage_event rollup diverges from llm_usage children: $it")
        }

        return violations
    }

    fun checkI12(): List<InvariantViolation> {
        val violations = mutableListOf<InvariantViolation>()
        val events =
            jdbc
                .sql(
                    """
                    SELECT id, tenant_id, feature, quantity, price_rule_type, price_effective_from,
                           rated_credits, total_cost_usd_micro
                      FROM usage_event
                     ORDER BY id ASC
                    """.trimIndent(),
                ).query { rs, _ ->
                    StoredUsageEvent(
                        id = rs.getObject("id", UUID::class.java),
                        tenantId = rs.getObject("tenant_id", UUID::class.java),
                        feature = rs.getString("feature"),
                        quantity = (rs.getObject("quantity") as? Number)?.toLong(),
                        priceRuleType = PricingRuleType.valueOf(rs.getString("price_rule_type")),
                        priceEffectiveFrom = rs.getTimestamp("price_effective_from").toInstant(),
                        ratedCredits = rs.getLong("rated_credits"),
                        totalCostUsd = UsdMicros(rs.getLong("total_cost_usd_micro")),
                    )
                }.list()

        for (event in events) {
            val nodes = loadNodesForEvent(event.id)
            val rule = pricingRules.findExactVersion(event.tenantId, event.feature, event.priceEffectiveFrom)
            val inputs =
                nodes.map { n ->
                    UsageNodeInput(
                        node = n.node,
                        model = n.model,
                        inputTokens = n.inputTokens,
                        outputTokens = n.outputTokens,
                        cacheReadTokens = n.cacheReadTokens,
                        cacheWriteTokens = n.cacheWriteTokens,
                        reportedCostUsd = if (n.costSource == CostSource.REPORTED) n.costUsd else null,
                    )
                }

            val recomputedRating = RatingEngine.rate(rule, event.quantity, inputs)
            if (recomputedRating.totalCredits.micros != event.ratedCredits) {
                violations +=
                    InvariantViolation(
                        "I12_EVENT_CREDITS_MISMATCH",
                        1L,
                        "Event ${event.id} credits mismatch: stored=${event.ratedCredits}, recomputed=${recomputedRating.totalCredits.micros}",
                    )
            }

            var recomputedCost = UsdMicros.ZERO
            nodes.forEachIndexed { idx, storedNode ->
                if (recomputedRating.nodeCredits[idx].micros != storedNode.ratedCredits) {
                    violations +=
                        InvariantViolation(
                            "I12_NODE_CREDITS_MISMATCH",
                            1L,
                            "Node ${storedNode.id} credits mismatch: stored=${storedNode.ratedCredits}, recomputed=${recomputedRating.nodeCredits[idx].micros}",
                        )
                }
                val catalogPrice =
                    storedNode.modelPriceEffectiveFrom?.let { pinned ->
                        modelPrices.findExactVersionOrNull(event.tenantId, storedNode.model, pinned)
                    }
                val recomputedNodeCost = CostCalculator.calculate(inputs[idx], catalogPrice)
                if (recomputedNodeCost.costUsd != storedNode.costUsd || recomputedNodeCost.costSource != storedNode.costSource) {
                    violations +=
                        InvariantViolation(
                            "I12_NODE_COST_MISMATCH",
                            1L,
                            "Node ${storedNode.id} cost mismatch: stored=(${storedNode.costSource},${storedNode.costUsd}), " +
                                "recomputed=(${recomputedNodeCost.costSource},${recomputedNodeCost.costUsd})",
                        )
                }
                recomputedCost += recomputedNodeCost.costUsd
            }

            if (recomputedCost != event.totalCostUsd) {
                violations +=
                    InvariantViolation(
                        "I12_EVENT_COST_MISMATCH",
                        1L,
                        "Event ${event.id} total USD cost mismatch: stored=${event.totalCostUsd}, recomputed=$recomputedCost",
                    )
            }
        }

        return violations
    }

    private fun loadNodesForEvent(usageEventId: UUID): List<StoredNodeRow> =
        jdbc
            .sql(
                """
                SELECT id, node, model, input_tokens, output_tokens, cache_read_tokens, cache_write_tokens,
                       rated_credits, model_price_effective_from, cost_usd_micro, cost_source
                  FROM llm_usage
                 WHERE usage_event_id = :eventId
                 ORDER BY id ASC
                """.trimIndent(),
            ).param("eventId", usageEventId)
            .query { rs, _ ->
                StoredNodeRow(
                    id = rs.getLong("id"),
                    node = rs.getString("node"),
                    model = rs.getString("model"),
                    inputTokens = rs.getLong("input_tokens"),
                    outputTokens = rs.getLong("output_tokens"),
                    cacheReadTokens = rs.getLong("cache_read_tokens"),
                    cacheWriteTokens = rs.getLong("cache_write_tokens"),
                    ratedCredits = rs.getLong("rated_credits"),
                    modelPriceEffectiveFrom = rs.getTimestamp("model_price_effective_from")?.toInstant(),
                    costUsd = UsdMicros(rs.getLong("cost_usd_micro")),
                    costSource = CostSource.valueOf(rs.getString("cost_source")),
                )
            }.list()

    private data class StoredUsageEvent(
        val id: UUID,
        val tenantId: UUID,
        val feature: String,
        val quantity: Long?,
        val priceRuleType: PricingRuleType,
        val priceEffectiveFrom: Instant,
        val ratedCredits: Long,
        val totalCostUsd: UsdMicros,
    )

    private data class StoredNodeRow(
        val id: Long,
        val node: String?,
        val model: String,
        val inputTokens: Long,
        val outputTokens: Long,
        val cacheReadTokens: Long,
        val cacheWriteTokens: Long,
        val ratedCredits: Long,
        val modelPriceEffectiveFrom: Instant?,
        val costUsd: UsdMicros,
        val costSource: CostSource,
    )
}
