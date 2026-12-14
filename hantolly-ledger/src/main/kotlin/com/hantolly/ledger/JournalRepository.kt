package com.hantolly.ledger

import com.hantolly.core.UuidV7
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.util.UUID

internal class JournalRepository(
    private val jdbc: JdbcClient,
) {
    fun insertTxn(
        tenantId: UUID,
        type: TxnType,
        refId: String? = null,
        actor: String? = null,
        reason: String? = null,
    ): UUID {
        val txnId = UuidV7.generate()
        jdbc
            .sql(
                """
                INSERT INTO journal_txn (id, tenant_id, type, ref_id, actor, reason)
                VALUES (:id, :tenantId, :type, :refId, :actor, :reason)
                """.trimIndent(),
            ).param("id", txnId)
            .param("tenantId", tenantId)
            .param("type", type.name)
            .param("refId", refId)
            .param("actor", actor)
            .param("reason", reason)
            .update()
        return txnId
    }

    fun insertEntry(
        txnId: UUID,
        accountId: Long,
        amount: Long,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO journal_entry (txn_id, account_id, amount)
                VALUES (:txnId, :accountId, :amount)
                """.trimIndent(),
            ).param("txnId", txnId)
            .param("accountId", accountId)
            .param("amount", amount)
            .update()
    }

    fun recordGrantedOutbox(
        tenantId: UUID,
        txnId: UUID,
        lotId: UUID,
        customerId: String,
        amountMicros: Long,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO outbox (tenant_id, topic, payload)
                VALUES (
                  :tenantId,
                  'ledger.granted',
                  jsonb_build_object(
                    'txn_id', CAST(:txnId AS text),
                    'lot_id', CAST(:lotId AS text),
                    'customer_id', CAST(:customerId AS text),
                    'amount', :amount
                  )
                )
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("txnId", txnId.toString())
            .param("lotId", lotId.toString())
            .param("customerId", customerId)
            .param("amount", amountMicros)
            .update()
    }

    fun recordExpiringOutbox(
        tenantId: UUID,
        lotId: UUID,
        customerId: String,
        stage: String,
        availableMicros: Long,
        expiresAt: Instant,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO outbox (tenant_id, topic, payload)
                VALUES (
                  :tenantId,
                  'ledger.lot.expiring',
                  jsonb_build_object(
                    'lot_id', CAST(:lotId AS text),
                    'customer_id', CAST(:customerId AS text),
                    'stage', CAST(:stage AS text),
                    'available', :available,
                    'expires_at', CAST(:expiresAt AS text)
                  )
                )
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("lotId", lotId.toString())
            .param("customerId", customerId)
            .param("stage", stage)
            .param("available", availableMicros)
            .param("expiresAt", expiresAt.toString())
            .update()
    }
}
