package com.hantolly.ledger

import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

internal data class LockedCustomerAccounts(
    val walletId: Long,
    val walletBalance: Long,
    val holdId: Long?,
    val holdBalance: Long?,
    val arrearsId: Long?,
    val arrearsBalance: Long?,
) {
    fun requireHoldId(): Long = checkNotNull(holdId) { "HOLD account was not locked for this transaction" }

    fun requireArrearsId(): Long = checkNotNull(arrearsId) { "ARREARS account was not locked for this transaction" }

    fun requireArrearsBalance(): Long = checkNotNull(arrearsBalance) { "ARREARS account was not locked for this transaction" }
}

internal class LedgerAccountRepository(
    private val jdbc: JdbcClient,
) {
    fun ensureAndLockCustomerAccounts(
        tenantId: UUID,
        customerId: String,
        lockHold: Boolean,
        lockArrears: Boolean,
    ): LockedCustomerAccounts {
        for (kind in CUSTOMER_ACCOUNT_KINDS) {
            jdbc
                .sql(
                    """
                    INSERT INTO account (tenant_id, kind, owner_ref, balance)
                    VALUES (:tenantId, :kind, :ownerRef, 0)
                    ON CONFLICT (tenant_id, kind, owner_ref) DO NOTHING
                    """.trimIndent(),
                ).param("tenantId", tenantId)
                .param("kind", kind.name)
                .param("ownerRef", customerId)
                .update()
        }

        val (walletId, walletBal) = lockCustomerAccount(tenantId, AccountKind.WALLET, customerId)
        val hold = if (lockHold) lockCustomerAccount(tenantId, AccountKind.HOLD, customerId) else null
        val arrears = if (lockArrears) lockCustomerAccount(tenantId, AccountKind.ARREARS, customerId) else null

        return LockedCustomerAccounts(
            walletId = walletId,
            walletBalance = walletBal,
            holdId = hold?.first,
            holdBalance = hold?.second,
            arrearsId = arrears?.first,
            arrearsBalance = arrears?.second,
        )
    }

    fun lockWalletIfExists(
        tenantId: UUID,
        customerId: String,
    ): Long? =
        jdbc
            .sql(
                """
                SELECT id
                  FROM account
                 WHERE tenant_id = :tenantId AND kind = 'WALLET' AND owner_ref = :customerId
                 FOR UPDATE
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .query(Long::class.java)
            .optional()
            .orElse(null)

    fun ensureSystemAccount(
        tenantId: UUID,
        kind: AccountKind,
        ownerRef: String? = null,
    ): Long {
        jdbc
            .sql(
                """
                INSERT INTO account (tenant_id, kind, owner_ref, balance)
                VALUES (:tenantId, :kind, :ownerRef, NULL)
                ON CONFLICT (tenant_id, kind, owner_ref) DO NOTHING
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("kind", kind.name)
            .param("ownerRef", ownerRef)
            .update()

        return if (ownerRef == null) {
            jdbc
                .sql("SELECT id FROM account WHERE tenant_id = :tenantId AND kind = :kind AND owner_ref IS NULL")
                .param("tenantId", tenantId)
                .param("kind", kind.name)
                .query(Long::class.java)
                .single()
        } else {
            jdbc
                .sql("SELECT id FROM account WHERE tenant_id = :tenantId AND kind = :kind AND owner_ref = :ownerRef")
                .param("tenantId", tenantId)
                .param("kind", kind.name)
                .param("ownerRef", ownerRef)
                .query(Long::class.java)
                .single()
        }
    }

    fun updateBalance(
        accountId: Long,
        newBalance: Long,
    ) {
        jdbc
            .sql("UPDATE account SET balance = :balance WHERE id = :id")
            .param("balance", newBalance)
            .param("id", accountId)
            .update()
    }

    fun addBalance(
        accountId: Long,
        delta: Long,
    ) {
        jdbc
            .sql("UPDATE account SET balance = balance + :delta WHERE id = :id")
            .param("delta", delta)
            .param("id", accountId)
            .update()
    }

    fun tryDeductBalance(
        accountId: Long,
        amount: Long,
    ): Boolean =
        jdbc
            .sql("UPDATE account SET balance = balance - :amount WHERE id = :id AND balance >= :amount")
            .param("amount", amount)
            .param("id", accountId)
            .update() > 0

    fun getCustomerBalances(
        tenantId: UUID,
        customerId: String,
    ): Map<AccountKind, Long> =
        jdbc
            .sql(
                """
                SELECT kind, balance
                  FROM account
                 WHERE tenant_id = :tenantId AND owner_ref = :customerId
                   AND kind IN ('WALLET', 'HOLD', 'ARREARS')
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .query { rs, _ -> AccountKind.valueOf(rs.getString("kind")) to rs.getLong("balance") }
            .list()
            .toMap()

    private fun lockCustomerAccount(
        tenantId: UUID,
        kind: AccountKind,
        customerId: String,
    ): Pair<Long, Long> =
        jdbc
            .sql(
                """
                SELECT id, balance
                  FROM account
                 WHERE tenant_id = :tenantId AND kind = :kind AND owner_ref = :ownerRef
                 FOR UPDATE
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("kind", kind.name)
            .param("ownerRef", customerId)
            .query { rs, _ -> rs.getLong("id") to rs.getLong("balance") }
            .single()

    companion object {
        private val CUSTOMER_ACCOUNT_KINDS = listOf(AccountKind.WALLET, AccountKind.HOLD, AccountKind.ARREARS)
    }
}
