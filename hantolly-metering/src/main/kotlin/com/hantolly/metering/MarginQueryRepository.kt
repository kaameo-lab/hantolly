package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import org.springframework.jdbc.core.SqlParameterValue
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.Types
import java.time.OffsetDateTime
import java.time.ZoneOffset

class MarginQueryRepository(
    private val jdbc: JdbcClient,
) {
    fun query(query: MarginQuery): List<MarginRow> =
        when (query.groupBy) {
            MarginGroupBy.Node -> queryByNode(query)
            MarginGroupBy.Feature -> queryByUsageEventGroup(query, "u.feature", null)
            MarginGroupBy.Customer -> queryByUsageEventGroup(query, "u.customer_id", null)
            MarginGroupBy.Plan -> queryByUsageEventGroup(query, "COALESCE(u.plan_code, '(unassigned)')", null)
            is MarginGroupBy.Tag -> queryByUsageEventGroup(query, "COALESCE(u.tags ->> :tagKey, '(untagged)')", query.groupBy.key)
        }

    private fun queryByUsageEventGroup(
        query: MarginQuery,
        groupExpr: String,
        tagKey: String?,
    ): List<MarginRow> {
        val sql =
            """
            WITH filtered_ue AS (
              SELECT ue.id, ue.request_id, ue.customer_id, ue.feature, ue.tags,
                     ue.rated_credits, ue.est_revenue_minor, ue.total_cost_usd_micro, ue.unpriced_calls,
                     ue.occurred_at, c.plan_code,
                     CASE
                       WHEN ue.request_id IS NOT NULL
                       THEN ROW_NUMBER() OVER (PARTITION BY ue.request_id ORDER BY ue.id)
                       ELSE NULL
                     END AS req_rn
                FROM usage_event ue
                LEFT JOIN customer c
                  ON c.tenant_id = ue.tenant_id AND c.customer_id = ue.customer_id
               WHERE ue.tenant_id = :tenantId
                 AND ue.occurred_at >= :from AND ue.occurred_at < :to
                 AND (CAST(:feature AS text) IS NULL OR ue.feature = :feature)
                 AND (CAST(:customerId AS text) IS NULL OR ue.customer_id = :customerId)
                 AND (CAST(:memberId AS text) IS NULL OR ue.member_id = :memberId)
            ),
            rev_by_req AS (
              SELECT request_id, SUM(est_revenue_minor)::bigint AS override_minor
                FROM revenue_event
               WHERE tenant_id = :tenantId AND request_id IS NOT NULL
               GROUP BY request_id
            ),
            effective_ue AS (
              SELECT u.*,
                     CASE
                       WHEN r.override_minor IS NOT NULL AND u.req_rn = 1 THEN r.override_minor
                       WHEN r.override_minor IS NOT NULL AND u.req_rn > 1 THEN 0
                       ELSE u.est_revenue_minor
                     END AS effective_revenue_minor,
                     (SELECT COUNT(*) FROM llm_usage lu WHERE lu.usage_event_id = u.id) AS call_count,
                     (SELECT x.minor_per_usd FROM display_exchange_rate x
                       WHERE x.tenant_id = :tenantId AND x.effective_from <= u.occurred_at
                       ORDER BY x.effective_from DESC LIMIT 1) AS fx_rate
                FROM filtered_ue u
                LEFT JOIN rev_by_req r ON r.request_id = u.request_id
            ),
            standalone_llm AS (
              SELECT COALESCE(lu.feature, '(unattributed)') AS feature,
                     COALESCE(lu.customer_id, '(unattributed)') AS customer_id,
                     c.plan_code,
                     lu.tags,
                     lu.cost_usd_micro,
                     CASE WHEN lu.cost_source = 'UNPRICED' THEN 1 ELSE 0 END AS unpriced_flag,
                     (SELECT x.minor_per_usd FROM display_exchange_rate x
                       WHERE x.tenant_id = :tenantId AND x.effective_from <= lu.occurred_at
                       ORDER BY x.effective_from DESC LIMIT 1) AS fx_rate
                FROM llm_usage lu
                LEFT JOIN customer c
                  ON c.tenant_id = lu.tenant_id AND c.customer_id = lu.customer_id
               WHERE lu.tenant_id = :tenantId
                 AND lu.usage_event_id IS NULL
                 AND lu.occurred_at >= :from AND lu.occurred_at < :to
                 AND (CAST(:feature AS text) IS NULL OR lu.feature = :feature)
                 AND (CAST(:customerId AS text) IS NULL OR lu.customer_id = :customerId)
                 AND (CAST(:memberId AS text) IS NULL OR lu.member_id = :memberId)
            ),
            combined AS (
              SELECT $groupExpr AS group_key,
                     1::bigint AS req_cnt,
                     u.call_count::bigint AS llm_cnt,
                     u.rated_credits::bigint AS credits,
                     u.effective_revenue_minor::bigint AS rev_minor,
                     u.total_cost_usd_micro::bigint AS cost_micro,
                     u.unpriced_calls::bigint AS unpriced_cnt,
                     CASE WHEN u.fx_rate IS NULL THEN 0
                          ELSE FLOOR(u.total_cost_usd_micro::numeric * u.fx_rate / 1000000) END::bigint AS cost_minor,
                     CASE WHEN u.fx_rate IS NULL AND u.total_cost_usd_micro > 0
                          THEN u.call_count - u.unpriced_calls ELSE 0 END::bigint AS unconverted_cnt
                FROM effective_ue u
              UNION ALL
              SELECT ${groupExpr.replace("u.", "s.")} AS group_key,
                     0::bigint AS req_cnt,
                     1::bigint AS llm_cnt,
                     0::bigint AS credits,
                     0::bigint AS rev_minor,
                     s.cost_usd_micro::bigint AS cost_micro,
                     s.unpriced_flag::bigint AS unpriced_cnt,
                     CASE WHEN s.fx_rate IS NULL THEN 0
                          ELSE FLOOR(s.cost_usd_micro::numeric * s.fx_rate / 1000000) END::bigint AS cost_minor,
                     CASE WHEN s.fx_rate IS NULL AND s.cost_usd_micro > 0 THEN 1 ELSE 0 END::bigint AS unconverted_cnt
                FROM standalone_llm s
            )
            SELECT group_key,
                   SUM(req_cnt)::bigint AS requests,
                   SUM(llm_cnt)::bigint AS llm_calls,
                   SUM(credits)::bigint AS rated_credits,
                   SUM(rev_minor)::bigint AS est_revenue_minor,
                   SUM(cost_micro)::bigint AS cost_usd_micro,
                   SUM(unpriced_cnt)::bigint AS unpriced_calls,
                   SUM(unconverted_cnt)::bigint AS unconverted_calls,
                   CASE WHEN SUM(unconverted_cnt) > 0 THEN NULL ELSE SUM(cost_minor) END::bigint AS cost_minor
              FROM combined
             GROUP BY group_key
             ORDER BY cost_usd_micro DESC, group_key ASC
            """.trimIndent()

        var spec = bindCommonParams(sql, query)
        if (tagKey != null) {
            spec = spec.param("tagKey", tagKey)
        }
        return spec
            .query { rs, _ ->
                MarginRow(
                    groupKey = rs.getString("group_key"),
                    requests = rs.getLong("requests"),
                    llmCalls = rs.getLong("llm_calls"),
                    ratedCredits = LedgerAmount(rs.getLong("rated_credits")),
                    estRevenueMinor = (rs.getObject("est_revenue_minor") as? Number)?.toLong(),
                    costUsd = UsdMicros(rs.getLong("cost_usd_micro")),
                    unpricedCalls = rs.getLong("unpriced_calls"),
                    costMinor = (rs.getObject("cost_minor") as? Number)?.toLong(),
                    unconvertedCalls = rs.getLong("unconverted_calls"),
                )
            }.list()
    }

    private fun queryByNode(query: MarginQuery): List<MarginRow> {
        val sql =
            """
            WITH filtered_ue AS (
              SELECT ue.id, ue.request_id, ue.price_rule_type, ue.rated_credits, ue.est_revenue_minor,
                     CASE
                       WHEN ue.request_id IS NOT NULL
                       THEN ROW_NUMBER() OVER (PARTITION BY ue.request_id ORDER BY ue.id)
                       ELSE NULL
                     END AS req_rn
                FROM usage_event ue
               WHERE ue.tenant_id = :tenantId
                 AND ue.occurred_at >= :from AND ue.occurred_at < :to
            ),
            rev_by_req AS (
              SELECT request_id, SUM(est_revenue_minor)::bigint AS override_minor
                FROM revenue_event
               WHERE tenant_id = :tenantId AND request_id IS NOT NULL
               GROUP BY request_id
            ),
            effective_ue AS (
              SELECT u.id, u.price_rule_type, u.rated_credits,
                     CASE
                       WHEN r.override_minor IS NOT NULL AND u.req_rn = 1 THEN r.override_minor
                       WHEN r.override_minor IS NOT NULL AND u.req_rn > 1 THEN 0
                       ELSE u.est_revenue_minor
                     END AS effective_revenue_minor
                FROM filtered_ue u
                LEFT JOIN rev_by_req r ON r.request_id = u.request_id
            )
            SELECT COALESCE(lu.node, '(unattributed)') AS group_key,
                   COUNT(DISTINCT lu.usage_event_id)::bigint AS requests,
                   COUNT(*)::bigint AS llm_calls,
                   SUM(lu.rated_credits)::bigint AS rated_credits,
                   CASE
                     WHEN BOOL_OR(eu.id IS NULL OR eu.price_rule_type <> 'MODEL_TOKEN_RATES') THEN NULL
                     ELSE SUM(
                       CASE
                         WHEN eu.rated_credits > 0
                         THEN FLOOR((eu.effective_revenue_minor::numeric * lu.rated_credits::numeric) / eu.rated_credits::numeric)
                         ELSE 0
                       END
                     )::bigint
                   END AS est_revenue_minor,
                   SUM(lu.cost_usd_micro)::bigint AS cost_usd_micro,
                   SUM(CASE WHEN lu.cost_source = 'UNPRICED' THEN 1 ELSE 0 END)::bigint AS unpriced_calls,
                   SUM(CASE WHEN fx.minor_per_usd IS NULL AND lu.cost_usd_micro > 0 THEN 1 ELSE 0 END)::bigint AS unconverted_calls,
                   CASE
                     WHEN BOOL_OR(fx.minor_per_usd IS NULL AND lu.cost_usd_micro > 0) THEN NULL
                     ELSE SUM(CASE WHEN fx.minor_per_usd IS NULL THEN 0
                                   ELSE FLOOR(lu.cost_usd_micro::numeric * fx.minor_per_usd / 1000000) END)
                   END::bigint AS cost_minor
              FROM llm_usage lu
              LEFT JOIN effective_ue eu ON eu.id = lu.usage_event_id
              LEFT JOIN LATERAL (SELECT x.minor_per_usd FROM display_exchange_rate x
                       WHERE x.tenant_id = :tenantId AND x.effective_from <= lu.occurred_at
                       ORDER BY x.effective_from DESC LIMIT 1) fx(minor_per_usd) ON TRUE
             WHERE lu.tenant_id = :tenantId
               AND lu.occurred_at >= :from AND lu.occurred_at < :to
               AND (CAST(:feature AS text) IS NULL OR lu.feature = :feature)
               AND (CAST(:customerId AS text) IS NULL OR lu.customer_id = :customerId)
               AND (CAST(:memberId AS text) IS NULL OR lu.member_id = :memberId)
             GROUP BY COALESCE(lu.node, '(unattributed)')
             ORDER BY cost_usd_micro DESC, group_key ASC
            """.trimIndent()

        return bindCommonParams(sql, query)
            .query { rs, _ ->
                MarginRow(
                    groupKey = rs.getString("group_key"),
                    requests = rs.getLong("requests"),
                    llmCalls = rs.getLong("llm_calls"),
                    ratedCredits = LedgerAmount(rs.getLong("rated_credits")),
                    estRevenueMinor = (rs.getObject("est_revenue_minor") as? Number)?.toLong(),
                    costUsd = UsdMicros(rs.getLong("cost_usd_micro")),
                    unpricedCalls = rs.getLong("unpriced_calls"),
                    costMinor = (rs.getObject("cost_minor") as? Number)?.toLong(),
                    unconvertedCalls = rs.getLong("unconverted_calls"),
                )
            }.list()
    }

    private fun bindCommonParams(
        sql: String,
        query: MarginQuery,
    ): JdbcClient.StatementSpec =
        jdbc
            .sql(sql)
            .param("tenantId", query.tenantId)
            .param("from", OffsetDateTime.ofInstant(query.from, ZoneOffset.UTC))
            .param("to", OffsetDateTime.ofInstant(query.to, ZoneOffset.UTC))
            .param("feature", SqlParameterValue(Types.VARCHAR, query.feature))
            .param("customerId", SqlParameterValue(Types.VARCHAR, query.customerId))
            .param("memberId", SqlParameterValue(Types.VARCHAR, query.memberId))
}
