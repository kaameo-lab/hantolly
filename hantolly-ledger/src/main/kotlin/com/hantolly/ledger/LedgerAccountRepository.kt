package com.hantolly.ledger

import com.hantolly.schema.jooq.tables.references.ACCOUNT
import org.jooq.DSLContext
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
    private val dsl: DSLContext,
) {
    fun ensureAndLockCustomerAccounts(
        tenantId: UUID,
        customerId: String,
        lockHold: Boolean,
        lockArrears: Boolean,
    ): LockedCustomerAccounts {
        for (kind in CUSTOMER_ACCOUNT_KINDS) {
            dsl
                .insertInto(ACCOUNT)
                .set(ACCOUNT.TENANT_ID, tenantId)
                .set(ACCOUNT.KIND, kind.name)
                .set(ACCOUNT.OWNER_REF, customerId)
                .set(ACCOUNT.BALANCE, 0L)
                .onConflict(ACCOUNT.TENANT_ID, ACCOUNT.KIND, ACCOUNT.OWNER_REF)
                .doNothing()
                .execute()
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
        dsl
            .select(ACCOUNT.ID)
            .from(ACCOUNT)
            .where(
                ACCOUNT.TENANT_ID.eq(tenantId),
                ACCOUNT.KIND.eq(AccountKind.WALLET.name),
                ACCOUNT.OWNER_REF.eq(customerId),
            ).forUpdate()
            .fetchOne(ACCOUNT.ID)

    fun ensureSystemAccount(
        tenantId: UUID,
        kind: AccountKind,
        ownerRef: String? = null,
    ): Long {
        dsl
            .insertInto(ACCOUNT)
            .set(ACCOUNT.TENANT_ID, tenantId)
            .set(ACCOUNT.KIND, kind.name)
            .set(ACCOUNT.OWNER_REF, ownerRef)
            .set(ACCOUNT.BALANCE, null as Long?)
            .onConflict(ACCOUNT.TENANT_ID, ACCOUNT.KIND, ACCOUNT.OWNER_REF)
            .doNothing()
            .execute()

        val ownerMatches = if (ownerRef == null) ACCOUNT.OWNER_REF.isNull else ACCOUNT.OWNER_REF.eq(ownerRef)
        return dsl
            .select(ACCOUNT.ID)
            .from(ACCOUNT)
            .where(ACCOUNT.TENANT_ID.eq(tenantId), ACCOUNT.KIND.eq(kind.name), ownerMatches)
            .fetchSingle()
            .req(ACCOUNT.ID)
    }

    fun updateBalance(
        accountId: Long,
        newBalance: Long,
    ) {
        dsl
            .update(ACCOUNT)
            .set(ACCOUNT.BALANCE, newBalance)
            .where(ACCOUNT.ID.eq(accountId))
            .execute()
    }

    fun addBalance(
        accountId: Long,
        delta: Long,
    ) {
        dsl
            .update(ACCOUNT)
            .set(ACCOUNT.BALANCE, ACCOUNT.BALANCE.plus(delta))
            .where(ACCOUNT.ID.eq(accountId))
            .execute()
    }

    /** Deducts only when the balance covers [amount]; the row count tells whether it did (no read-then-write race). */
    fun tryDeductBalance(
        accountId: Long,
        amount: Long,
    ): Boolean =
        dsl
            .update(ACCOUNT)
            .set(ACCOUNT.BALANCE, ACCOUNT.BALANCE.minus(amount))
            .where(ACCOUNT.ID.eq(accountId), ACCOUNT.BALANCE.ge(amount))
            .execute() > 0

    fun getCustomerBalances(
        tenantId: UUID,
        customerId: String,
    ): Map<AccountKind, Long> =
        dsl
            .select(ACCOUNT.KIND, ACCOUNT.BALANCE)
            .from(ACCOUNT)
            .where(
                ACCOUNT.TENANT_ID.eq(tenantId),
                ACCOUNT.OWNER_REF.eq(customerId),
                ACCOUNT.KIND.`in`(CUSTOMER_ACCOUNT_KINDS.map { it.name }),
            ).fetch { AccountKind.valueOf(it.req(ACCOUNT.KIND)) to it.req(ACCOUNT.BALANCE) }
            .toMap()

    private fun lockCustomerAccount(
        tenantId: UUID,
        kind: AccountKind,
        customerId: String,
    ): Pair<Long, Long> =
        dsl
            .select(ACCOUNT.ID, ACCOUNT.BALANCE)
            .from(ACCOUNT)
            .where(ACCOUNT.TENANT_ID.eq(tenantId), ACCOUNT.KIND.eq(kind.name), ACCOUNT.OWNER_REF.eq(customerId))
            .forUpdate()
            .fetchSingle { it.req(ACCOUNT.ID) to it.req(ACCOUNT.BALANCE) }

    companion object {
        private val CUSTOMER_ACCOUNT_KINDS = listOf(AccountKind.WALLET, AccountKind.HOLD, AccountKind.ARREARS)
    }
}
