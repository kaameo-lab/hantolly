package com.hantolly.ledger

import com.hantolly.core.UuidV7
import com.hantolly.schema.jooq.tables.references.JOURNAL_ENTRY
import com.hantolly.schema.jooq.tables.references.JOURNAL_TXN
import com.hantolly.schema.jooq.tables.references.OUTBOX
import org.jooq.DSLContext
import org.jooq.JSONEntry
import org.jooq.impl.DSL
import java.time.Instant
import java.util.UUID

internal class JournalRepository(
    private val dsl: DSLContext,
) {
    fun insertTxn(
        tenantId: UUID,
        type: TxnType,
        refId: String? = null,
        actor: String? = null,
        reason: String? = null,
    ): UUID {
        val txnId = UuidV7.generate()
        dsl
            .insertInto(JOURNAL_TXN)
            .set(JOURNAL_TXN.ID, txnId)
            .set(JOURNAL_TXN.TENANT_ID, tenantId)
            .set(JOURNAL_TXN.TYPE, type.name)
            .set(JOURNAL_TXN.REF_ID, refId)
            .set(JOURNAL_TXN.ACTOR, actor)
            .set(JOURNAL_TXN.REASON, reason)
            .execute()
        return txnId
    }

    fun insertEntry(
        txnId: UUID,
        accountId: Long,
        amount: Long,
    ) {
        dsl
            .insertInto(JOURNAL_ENTRY)
            .set(JOURNAL_ENTRY.TXN_ID, txnId)
            .set(JOURNAL_ENTRY.ACCOUNT_ID, accountId)
            .set(JOURNAL_ENTRY.AMOUNT, amount)
            .execute()
    }

    fun recordGrantedOutbox(
        tenantId: UUID,
        txnId: UUID,
        lotId: UUID,
        customerId: String,
        amountMicros: Long,
    ) {
        insertOutbox(
            tenantId,
            "ledger.granted",
            DSL.key("txn_id").value(txnId.toString()),
            DSL.key("lot_id").value(lotId.toString()),
            DSL.key("customer_id").value(customerId),
            DSL.key("amount").value(amountMicros),
        )
    }

    fun recordExpiringOutbox(
        tenantId: UUID,
        lotId: UUID,
        customerId: String,
        stage: String,
        availableMicros: Long,
        expiresAt: Instant,
    ) {
        insertOutbox(
            tenantId,
            "ledger.lot.expiring",
            DSL.key("lot_id").value(lotId.toString()),
            DSL.key("customer_id").value(customerId),
            DSL.key("stage").value(stage),
            DSL.key("available").value(availableMicros),
            DSL.key("expires_at").value(expiresAt.toString()),
        )
    }

    /** Builds the payload with the database's jsonb_build_object, so any string is escaped into valid JSON. */
    private fun insertOutbox(
        tenantId: UUID,
        topic: String,
        vararg payload: JSONEntry<*>,
    ) {
        dsl
            .insertInto(OUTBOX)
            .set(OUTBOX.TENANT_ID, tenantId)
            .set(OUTBOX.TOPIC, topic)
            .set(OUTBOX.PAYLOAD, DSL.jsonbObject(*payload))
            .execute()
    }
}
