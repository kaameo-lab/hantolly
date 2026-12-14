package com.hantolly.proof

import org.springframework.jdbc.core.simple.JdbcClient

data class InvariantViolation(
    val invariant: String,
    val count: Long,
    val detail: String? = null,
)

/**
 * Executes ledger SQL invariants (I1-I6, I8a, I8b, I9, I10a-c). Every query returning 0 rows means PASS.
 */
class InvariantChecker(
    private val jdbc: JdbcClient,
) {
    private val queries: Map<String, String> =
        linkedMapOf(
            "I1_DOUBLE_ENTRY_ZERO_SUM" to
                """
                SELECT COUNT(*) FROM (
                  SELECT t.tenant_id
                    FROM journal_entry e JOIN journal_txn t ON t.id = e.txn_id
                   GROUP BY t.tenant_id
                  HAVING SUM(e.amount) <> 0
                ) v
                """.trimIndent(),
            "I2_SNAPSHOT_MATCHES_JOURNAL" to
                """
                SELECT COUNT(*) FROM (
                  SELECT a.id
                    FROM account a LEFT JOIN journal_entry e ON e.account_id = a.id
                   WHERE a.kind IN ('WALLET', 'HOLD', 'ARREARS')
                   GROUP BY a.id, a.balance
                  HAVING a.balance <> COALESCE(SUM(e.amount), 0)
                ) v
                """.trimIndent(),
            "I3_ACCOUNT_SIGN_BOUNDS" to
                """
                SELECT COUNT(*) FROM account
                 WHERE (kind IN ('WALLET', 'HOLD') AND balance < 0)
                    OR (kind = 'ARREARS' AND balance > 0)
                """.trimIndent(),
            "I4_IDEMPOTENT_RESERVATIONS" to
                """
                SELECT COUNT(*) FROM (
                  SELECT tenant_id, idem_key
                    FROM reservation
                   GROUP BY tenant_id, idem_key
                  HAVING COUNT(*) > 1
                ) v
                """.trimIndent(),
            // HOLD = units held from lots + Arrears held by open reservations under the shortfall limit
            "I5_LOT_MATCHES_ACCOUNT_SNAPSHOT" to
                """
                WITH lot_sum AS (
                  SELECT tenant_id, customer_id, SUM(available) AS avail, SUM(held) AS held
                    FROM ledger_lot
                   GROUP BY tenant_id, customer_id
                ),
                arrears_hold AS (
                  SELECT tenant_id, customer_id, SUM(arrears_held) AS held
                    FROM reservation
                   WHERE status = 'HELD'
                   GROUP BY tenant_id, customer_id
                )
                SELECT COUNT(*)
                  FROM account a
                  LEFT JOIN lot_sum l ON l.tenant_id = a.tenant_id AND l.customer_id = a.owner_ref
                  LEFT JOIN arrears_hold h ON h.tenant_id = a.tenant_id AND h.customer_id = a.owner_ref
                 WHERE a.kind IN ('WALLET', 'HOLD')
                   AND a.balance <> CASE WHEN a.kind = 'WALLET' THEN COALESCE(l.avail, 0)
                                         ELSE COALESCE(l.held, 0) + COALESCE(h.held, 0) END
                """.trimIndent(),
            "I6_LOT_REVENUE_AND_REFUND_BOUNDS" to
                """
                SELECT COUNT(*) FROM ledger_lot
                 WHERE recognized_minor + refunded_minor > paid_minor
                    OR (consumed = granted AND recognized_minor <> paid_minor)
                """.trimIndent(),
            "I8a_NO_RESERVE_AFTER_LOT_EXPIRY" to
                """
                SELECT COUNT(*)
                  FROM reservation r
                  JOIN lot_hold h ON h.reservation_id = r.id
                  JOIN ledger_lot l ON l.id = h.lot_id
                 WHERE l.expires_at IS NOT NULL AND r.created_at > l.expires_at
                """.trimIndent(),
            "I8b_NO_DEBIT_AFTER_LOT_EXPIRY" to
                """
                SELECT COUNT(*)
                  FROM lot_consumption c
                  JOIN ledger_lot l ON l.id = c.lot_id
                  JOIN journal_txn t ON t.id = c.txn_id
                 WHERE t.type = 'DEBIT' AND l.expires_at IS NOT NULL AND t.created_at > l.expires_at
                """.trimIndent(),
            // Arrears may coexist with a positive Wallet (promotions, period billing), but only paid lots settle them (ADR-0008).
            "I9_SETTLE_ONLY_FROM_PAID_LOTS" to
                """
                SELECT COUNT(*)
                  FROM lot_consumption c
                  JOIN journal_txn t ON t.id = c.txn_id
                  JOIN ledger_lot l ON l.id = c.lot_id
                 WHERE t.type = 'SETTLE' AND l.paid_minor = 0
                """.trimIndent(),
            // The ARREARS account equals open Arrears items plus Arrears held by open reservations
            "I10a_ARREARS_ITEMS_MATCH_ACCOUNT" to
                """
                WITH open_items AS (
                  SELECT tenant_id, customer_id, SUM(amount - settled) AS owed
                    FROM arrears_item
                   GROUP BY tenant_id, customer_id
                ),
                arrears_hold AS (
                  SELECT tenant_id, customer_id, SUM(arrears_held) AS held
                    FROM reservation
                   WHERE status = 'HELD'
                   GROUP BY tenant_id, customer_id
                )
                SELECT COUNT(*)
                  FROM account a
                  LEFT JOIN open_items o ON o.tenant_id = a.tenant_id AND o.customer_id = a.owner_ref
                  LEFT JOIN arrears_hold h ON h.tenant_id = a.tenant_id AND h.customer_id = a.owner_ref
                 WHERE a.kind = 'ARREARS' AND -a.balance <> COALESCE(o.owed, 0) + COALESCE(h.held, 0)
                """.trimIndent(),
            // Shortfall Arrears never take open non-outage Arrears above the limit in effect; overrun may (ADR-0008)
            "I10b_SHORTFALL_WITHIN_LIMIT" to
                """
                SELECT COUNT(*) FROM arrears_item
                 WHERE reason = 'SHORTFALL'
                   AND (shortfall_limit IS NULL OR owed_before IS NULL OR owed_before + amount > shortfall_limit)
                """.trimIndent(),
            // One payment settles exactly once, and its POSTPAID lot is spent entirely on Arrears
            "I10c_ONE_SETTLEMENT_PER_PAYMENT" to
                """
                SELECT COUNT(*) FROM (
                  SELECT tenant_id, source_ref
                    FROM ledger_lot
                   WHERE source_type = 'POSTPAID'
                   GROUP BY tenant_id, source_ref
                  HAVING COUNT(*) > 1
                  UNION ALL
                  SELECT tenant_id, source_ref
                    FROM ledger_lot
                   WHERE source_type = 'POSTPAID' AND consumed <> granted
                ) v
                """.trimIndent(),
        )

    fun checkAll(): List<InvariantViolation> =
        queries.mapNotNull { (name, sql) ->
            val count = jdbc.sql(sql).query(Long::class.java).single()
            if (count > 0L) InvariantViolation(name, count) else null
        }
}
