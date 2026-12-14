package com.hantolly.ledger

import com.hantolly.core.LedgerAmount
import com.hantolly.core.UuidV7
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

/**
 * Unit-agnostic double-entry ledger engine backed by PostgreSQL and Spring JdbcClient.
 *
 * Deadlock-free lock order enforced on every mutating operation (ADR-0003):
 * 1. account(WALLET:{customer}) FOR UPDATE
 * 2. account(HOLD:{customer}) FOR UPDATE (when needed)
 * 3. account(ARREARS:{customer}) FOR UPDATE (when needed)
 * 4. reservation FOR UPDATE (when needed)
 * 5. ledger_lot / arrears_item FOR UPDATE (deterministic order)
 */
class LedgerEngine(
    jdbc: JdbcClient,
    transactionManager: PlatformTransactionManager,
) {
    private val accountRepo = LedgerAccountRepository(jdbc)
    private val journalRepo = JournalRepository(jdbc)
    private val lotRepo = LedgerLotRepository(jdbc)
    private val reservationRepo = ReservationRepository(jdbc)

    private val readCommittedTx =
        TransactionTemplate(transactionManager).apply {
            isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRED
        }

    fun grant(cmd: GrantCommand): GrantResult =
        readCommittedTx.execute {
            val accounts =
                accountRepo.ensureAndLockCustomerAccounts(
                    tenantId = cmd.tenantId,
                    customerId = cmd.customerId,
                    lockHold = false,
                    lockArrears = true,
                )
            val issuedAccountId = accountRepo.ensureSystemAccount(cmd.tenantId, AccountKind.ISSUED)
            val grantTxnId = journalRepo.insertTxn(cmd.tenantId, TxnType.GRANT, refId = cmd.sourceRef)
            journalRepo.insertEntry(grantTxnId, issuedAccountId, -cmd.amount.micros)
            journalRepo.insertEntry(grantTxnId, accounts.walletId, cmd.amount.micros)

            val walletAfterGrant = Math.addExact(accounts.walletBalance, cmd.amount.micros)
            accountRepo.updateBalance(accounts.walletId, walletAfterGrant)

            val lotId =
                lotRepo.insertLot(
                    LotInsertSpec(
                        tenantId = cmd.tenantId,
                        customerId = cmd.customerId,
                        grantedMicros = cmd.amount.micros,
                        paidMinor = cmd.paidMinor,
                        expiresAt = cmd.expiresAt,
                        sourceType = cmd.sourceType,
                        sourceRef = cmd.sourceRef,
                    ),
                )

            val settlement =
                settleArrearsFromLot(
                    SettlementContext(
                        tenantId = cmd.tenantId,
                        customerId = cmd.customerId,
                        accounts = accounts,
                        walletBalance = walletAfterGrant,
                        lotId = lotId,
                        lotGrantedMicros = cmd.amount.micros,
                        lotPaidMinor = cmd.paidMinor,
                    ),
                )

            journalRepo.recordGrantedOutbox(
                tenantId = cmd.tenantId,
                txnId = grantTxnId,
                lotId = lotId,
                customerId = cmd.customerId,
                amountMicros = cmd.amount.micros,
            )

            GrantResult(
                txnId = grantTxnId,
                lotId = lotId,
                settledArrears = LedgerAmount(settlement.settledMicros),
                walletBalance = LedgerAmount(settlement.walletBalance),
                arrearsBalance = LedgerAmount(settlement.arrearsBalance),
            )
        }

    fun reserve(cmd: ReserveCommand): ReserveResult =
        readCommittedTx.execute {
            val accounts =
                accountRepo.ensureAndLockCustomerAccounts(
                    tenantId = cmd.tenantId,
                    customerId = cmd.customerId,
                    lockHold = true,
                    lockArrears = false,
                )
            val expiredSum = expireOverdueLots(cmd.tenantId, cmd.customerId, accounts.walletId)
            val currentWallet = Math.subtractExact(accounts.walletBalance, expiredSum)
            val required = cmd.unitPrice * cmd.quantity
            val reservationId = UuidV7.generate()
            val expiresAt = reservationRepo.computeExpiry(cmd.ttlSeconds)

            if (required.micros > 0L) {
                if (!accountRepo.tryDeductBalance(accounts.walletId, required.micros)) {
                    throw InsufficientBalanceException(LedgerAmount(currentWallet), required)
                }
                accountRepo.addBalance(accounts.requireHoldId(), required.micros)
            }

            reservationRepo.insert(
                ReservationInsertSpec(
                    id = reservationId,
                    tenantId = cmd.tenantId,
                    customerId = cmd.customerId,
                    feature = cmd.feature,
                    idemKey = cmd.idemKey,
                    quantity = cmd.quantity,
                    priceFrom = cmd.priceFrom,
                    unitPrice = cmd.unitPrice.micros,
                    amount = required.micros,
                    expiresAt = expiresAt,
                ),
            )

            if (required.micros > 0L) {
                holdLotsFifo(cmd.tenantId, cmd.customerId, reservationId, required.micros)
                val txnId = journalRepo.insertTxn(cmd.tenantId, TxnType.RESERVE, refId = reservationId.toString())
                journalRepo.insertEntry(txnId, accounts.walletId, -required.micros)
                journalRepo.insertEntry(txnId, accounts.requireHoldId(), required.micros)
            }

            ReserveResult(
                reservationId = reservationId,
                reservedAmount = required,
                priceFrom = cmd.priceFrom,
                walletBalance = LedgerAmount(Math.subtractExact(currentWallet, required.micros)),
                expiresAt = expiresAt,
            )
        }

    fun commit(cmd: CommitCommand): CommitResult =
        readCommittedTx.execute {
            val (accounts, res) = lockHeldReservation(cmd.tenantId, cmd.reservationId)
            commitLocked(
                tenantId = cmd.tenantId,
                accounts = accounts,
                res = res,
                quantityActual = cmd.quantityActual,
                requestId = cmd.requestId,
            )
        }

    fun release(cmd: ReleaseCommand): ReleaseResult =
        readCommittedTx.execute {
            val (accounts, res) = lockHeldReservation(cmd.tenantId, cmd.reservationId)
            val holds = reservationRepo.findLotHolds(cmd.reservationId)
            val lockedLots = lotRepo.lockLotsById(holds.map { it.lotId })
            val releaseOutcome = releaseLotHolds(holds, lockedLots, res.amount)

            val newWalletBalance = Math.addExact(accounts.walletBalance, releaseOutcome.returnedToWallet)
            if (res.amount > 0L) {
                accountRepo.addBalance(accounts.requireHoldId(), -res.amount)
            }
            if (releaseOutcome.returnedToWallet > 0L) {
                accountRepo.updateBalance(accounts.walletId, newWalletBalance)
            }

            val releaseTxnId =
                if (res.amount > 0L) {
                    recordReleaseJournal(cmd.tenantId, cmd.reservationId, accounts, res.amount, releaseOutcome)
                } else {
                    null
                }

            val targetStatus = if (cmd.markExpired) ReservationStatus.EXPIRED else ReservationStatus.RELEASED
            reservationRepo.markFinalized(cmd.reservationId, targetStatus, committedAmount = 0L)

            ReleaseResult(
                txnId = releaseTxnId,
                returnedToWallet = LedgerAmount(releaseOutcome.returnedToWallet),
                expiredAmount = LedgerAmount(releaseOutcome.expiredAmount),
                walletBalance = LedgerAmount(newWalletBalance),
            )
        }

    fun debit(cmd: DebitCommand): DebitResult =
        readCommittedTx.execute {
            val accounts =
                accountRepo.ensureAndLockCustomerAccounts(
                    tenantId = cmd.tenantId,
                    customerId = cmd.customerId,
                    lockHold = true,
                    lockArrears = true,
                )

            reconcileOfflineReservation(cmd, accounts)?.let { return@execute it }

            val expiredSum = expireOverdueLots(cmd.tenantId, cmd.customerId, accounts.walletId)
            val currentWallet = Math.subtractExact(accounts.walletBalance, expiredSum)
            val required = cmd.unitPrice * cmd.quantity
            val currentArrears = accounts.requireArrearsBalance()

            if (required.micros == 0L) {
                return@execute DebitResult(
                    txnId = null,
                    debitedFromWallet = LedgerAmount.ZERO,
                    addedToArrears = LedgerAmount.ZERO,
                    recognizedMinor = 0L,
                    walletBalance = LedgerAmount(currentWallet),
                    arrearsBalance = LedgerAmount(currentArrears),
                )
            }

            val fromWallet = minOf(currentWallet, required.micros)
            val toArrears = Math.subtractExact(required.micros, fromWallet)
            if (!cmd.offline && toArrears > 0L) {
                throw InsufficientBalanceException(LedgerAmount(currentWallet), required)
            }

            val txnId = journalRepo.insertTxn(cmd.tenantId, TxnType.DEBIT, refId = cmd.requestId ?: cmd.originKey)
            val consumedAccountId = accountRepo.ensureSystemAccount(cmd.tenantId, AccountKind.CONSUMED, cmd.feature)
            journalRepo.insertEntry(txnId, consumedAccountId, required.micros)

            val totalRecognized =
                if (fromWallet > 0L) {
                    consumeLotsForDebit(cmd, txnId, accounts.walletId, currentWallet, fromWallet)
                } else {
                    0L
                }

            val newArrears =
                if (toArrears > 0L) {
                    recordDebitArrears(cmd, txnId, accounts, toArrears)
                } else {
                    currentArrears
                }

            DebitResult(
                txnId = txnId,
                debitedFromWallet = LedgerAmount(fromWallet),
                addedToArrears = LedgerAmount(toArrears),
                recognizedMinor = totalRecognized,
                walletBalance = LedgerAmount(Math.subtractExact(currentWallet, fromWallet)),
                arrearsBalance = LedgerAmount(newArrears),
            )
        }

    fun refund(cmd: RefundCommand): RefundResult =
        readCommittedTx.execute {
            val customerId =
                lotRepo.findCustomerId(cmd.tenantId, cmd.lotId)
                    ?: throw LotNotFoundException(cmd.lotId)

            val accounts =
                accountRepo.ensureAndLockCustomerAccounts(
                    tenantId = cmd.tenantId,
                    customerId = customerId,
                    lockHold = false,
                    lockArrears = false,
                )
            val expiredSum = expireOverdueLots(cmd.tenantId, customerId, accounts.walletId)
            val currentWallet = Math.subtractExact(accounts.walletBalance, expiredSum)
            val lot = lotRepo.lockForRefund(cmd.tenantId, cmd.lotId)

            val maxRefundableMinor = lot.paidMinor - lot.recognizedMinor - lot.refundedMinor
            if (cmd.refundedMinor > maxRefundableMinor) {
                throw RefundExceedsPaidException(cmd.lotId, maxRefundableMinor, cmd.refundedMinor)
            }

            val issuedAccountId = accountRepo.ensureSystemAccount(cmd.tenantId, AccountKind.ISSUED)
            val txnId =
                journalRepo.insertTxn(
                    tenantId = cmd.tenantId,
                    type = TxnType.REFUND,
                    refId = cmd.lotId.toString(),
                    actor = cmd.actor,
                    reason = cmd.reason,
                )

            val newWalletBalance =
                when (cmd.source) {
                    RefundSource.AVAILABLE -> {
                        applyRefundFromAvailable(cmd, lot, accounts.walletId, currentWallet, issuedAccountId, txnId)
                    }

                    RefundSource.EXPIRED -> {
                        applyRefundFromExpired(cmd, lot, currentWallet, issuedAccountId, txnId)
                    }
                }

            RefundResult(
                txnId = txnId,
                lotId = cmd.lotId,
                refundedAmount = cmd.amount,
                refundedMinor = cmd.refundedMinor,
                walletBalance = LedgerAmount(newWalletBalance),
            )
        }

    fun adjust(cmd: AdjustCommand): AdjustResult =
        readCommittedTx.execute {
            val isPositive = cmd.delta.micros > 0L
            val accounts =
                accountRepo.ensureAndLockCustomerAccounts(
                    tenantId = cmd.tenantId,
                    customerId = cmd.customerId,
                    lockHold = false,
                    lockArrears = isPositive,
                )
            val issuedAccountId = accountRepo.ensureSystemAccount(cmd.tenantId, AccountKind.ISSUED)

            if (isPositive) {
                adjustPositive(cmd, accounts, issuedAccountId)
            } else {
                adjustNegative(cmd, accounts, issuedAccountId)
            }
        }

    fun expireCustomerOverdueLots(
        tenantId: UUID,
        customerId: String,
    ): LedgerAmount =
        readCommittedTx.execute {
            val accounts =
                accountRepo.ensureAndLockCustomerAccounts(
                    tenantId = tenantId,
                    customerId = customerId,
                    lockHold = false,
                    lockArrears = false,
                )
            LedgerAmount(expireOverdueLots(tenantId, customerId, accounts.walletId))
        }

    fun getBalance(
        tenantId: UUID,
        customerId: String,
    ): BalanceSnapshot {
        val balances = accountRepo.getCustomerBalances(tenantId, customerId)
        val lots = lotRepo.findActiveOrHeldLots(tenantId, customerId)
        return BalanceSnapshot(
            customerId = customerId,
            wallet = LedgerAmount(balances[AccountKind.WALLET] ?: 0L),
            held = LedgerAmount(balances[AccountKind.HOLD] ?: 0L),
            arrears = LedgerAmount(balances[AccountKind.ARREARS] ?: 0L),
            lots = lots,
        )
    }

    private fun lockHeldReservation(
        tenantId: UUID,
        reservationId: UUID,
    ): Pair<LockedCustomerAccounts, ReservationRow> {
        val customerId =
            reservationRepo.findCustomerId(tenantId, reservationId)
                ?: throw ReservationNotFoundException(reservationId)

        val accounts =
            accountRepo.ensureAndLockCustomerAccounts(
                tenantId = tenantId,
                customerId = customerId,
                lockHold = true,
                lockArrears = false,
            )
        val res = reservationRepo.lockForUpdate(tenantId, reservationId)
        when (res.status) {
            ReservationStatus.EXPIRED -> {
                throw ReservationExpiredException(reservationId)
            }

            ReservationStatus.COMMITTED, ReservationStatus.RELEASED -> {
                throw ReservationAlreadyFinalizedException(reservationId, res.status)
            }

            ReservationStatus.HELD -> {
                return accounts to res
            }
        }
    }

    private fun holdLotsFifo(
        tenantId: UUID,
        customerId: String,
        reservationId: UUID,
        requiredMicros: Long,
    ) {
        var remaining = requiredMicros
        var holdOrder = 1
        for (lot in lotRepo.lockActiveLotsFifo(tenantId, customerId)) {
            if (remaining <= 0L) break
            val take = minOf(remaining, lot.available)
            lotRepo.holdFromLot(lot.id, take)
            reservationRepo.insertLotHold(reservationId, lot.id, holdOrder++, take)
            remaining -= take
        }
        check(remaining == 0L) { "$LOT_INVARIANT_BROKEN_PREFIX$remaining micros" }
    }

    private fun commitLocked(
        tenantId: UUID,
        accounts: LockedCustomerAccounts,
        res: ReservationRow,
        quantityActual: Long?,
        requestId: String?,
    ): CommitResult {
        val qtyActual = quantityActual ?: res.quantity
        if (qtyActual < 0L || qtyActual > res.quantity) {
            throw ExceedsReservedQuantityException(res.quantity, qtyActual)
        }

        val commitAmt = Math.multiplyExact(qtyActual, res.unitPrice)
        val releaseAmt = Math.subtractExact(res.amount, commitAmt)
        val holds = reservationRepo.findLotHolds(res.id)
        val lockedLots = lotRepo.lockLotsById(holds.map { it.lotId })

        // Release excess in reverse hold_order (latest-expiring lot first)
        val releaseOutcome = releaseLotHolds(holds.asReversed(), lockedLots, releaseAmt)
        val consumptions = consumeRemainingHolds(holds, lockedLots, releaseOutcome.releasedByLot)
        val totalRecognized = consumptions.sumOf { it.revenueMinor }

        val newWalletBalance = Math.addExact(accounts.walletBalance, releaseOutcome.returnedToWallet)
        if (res.amount > 0L) {
            accountRepo.addBalance(accounts.requireHoldId(), -res.amount)
        }
        if (releaseOutcome.returnedToWallet > 0L) {
            accountRepo.updateBalance(accounts.walletId, newWalletBalance)
        }

        val commitTxnId =
            if (res.amount > 0L) {
                recordCommitJournal(tenantId, res, accounts, commitAmt, releaseOutcome, consumptions)
            } else {
                null
            }

        reservationRepo.markFinalized(res.id, ReservationStatus.COMMITTED, commitAmt, requestId)

        return CommitResult(
            txnId = commitTxnId,
            committedAmount = LedgerAmount(commitAmt),
            releasedAmount = LedgerAmount(releaseAmt),
            recognizedMinor = totalRecognized,
            walletBalance = LedgerAmount(newWalletBalance),
        )
    }

    private fun releaseLotHolds(
        orderedHolds: List<LotHoldRow>,
        lockedLots: Map<UUID, LockedLotRow>,
        releaseLimit: Long,
    ): HoldReleaseOutcome {
        val releasedByLot = mutableMapOf<UUID, Long>()
        var remaining = releaseLimit
        var toWallet = 0L
        var toExpired = 0L

        for (hold in orderedHolds) {
            if (remaining <= 0L) break
            val rel = minOf(remaining, hold.amount)
            releasedByLot[hold.lotId] = rel
            remaining -= rel

            val lot = lockedLots.getValue(hold.lotId)
            if (lot.isExpiredNow) {
                lotRepo.releaseHeldToExpired(lot.id, rel)
                toExpired = Math.addExact(toExpired, rel)
            } else {
                lotRepo.releaseHeldToAvailable(lot.id, rel)
                toWallet = Math.addExact(toWallet, rel)
            }
        }
        return HoldReleaseOutcome(releasedByLot, toWallet, toExpired)
    }

    private fun consumeRemainingHolds(
        holds: List<LotHoldRow>,
        lockedLots: Map<UUID, LockedLotRow>,
        releasedByLot: Map<UUID, Long>,
    ): List<ConsumedLotSlice> {
        val slices = mutableListOf<ConsumedLotSlice>()
        for (hold in holds) {
            val used = hold.amount - (releasedByLot[hold.lotId] ?: 0L)
            if (used <= 0L) continue

            val lot = lockedLots.getValue(hold.lotId)
            val newConsumed = Math.addExact(lot.consumed, used)
            val (newRec, deltaRev) =
                RevenueRecognition.incrementalRecognizedMinor(
                    paidMinor = lot.paidMinor,
                    previousRecognizedMinor = lot.recognizedMinor,
                    newConsumedMicros = newConsumed,
                    grantedMicros = lot.granted,
                )
            lotRepo.consumeFromHeld(lot.id, used, newConsumed, newRec)
            slices += ConsumedLotSlice(lot.id, used, deltaRev)
        }
        return slices
    }

    private fun recordCommitJournal(
        tenantId: UUID,
        res: ReservationRow,
        accounts: LockedCustomerAccounts,
        commitAmt: Long,
        releaseOutcome: HoldReleaseOutcome,
        consumptions: List<ConsumedLotSlice>,
    ): UUID {
        val txnId = journalRepo.insertTxn(tenantId, TxnType.COMMIT, refId = res.id.toString())
        journalRepo.insertEntry(txnId, accounts.requireHoldId(), -res.amount)
        if (commitAmt > 0L) {
            val consumedAccountId = accountRepo.ensureSystemAccount(tenantId, AccountKind.CONSUMED, res.feature)
            journalRepo.insertEntry(txnId, consumedAccountId, commitAmt)
        }
        if (releaseOutcome.returnedToWallet > 0L) {
            journalRepo.insertEntry(txnId, accounts.walletId, releaseOutcome.returnedToWallet)
        }
        if (releaseOutcome.expiredAmount > 0L) {
            val expiredAccountId = accountRepo.ensureSystemAccount(tenantId, AccountKind.EXPIRED)
            journalRepo.insertEntry(txnId, expiredAccountId, releaseOutcome.expiredAmount)
        }
        for (slice in consumptions) {
            lotRepo.insertConsumption(
                LotConsumptionInsert(txnId, slice.lotId, res.feature, slice.usedMicros, slice.revenueMinor),
            )
        }
        return txnId
    }

    private fun recordReleaseJournal(
        tenantId: UUID,
        reservationId: UUID,
        accounts: LockedCustomerAccounts,
        reservedAmount: Long,
        releaseOutcome: HoldReleaseOutcome,
    ): UUID {
        val txnId = journalRepo.insertTxn(tenantId, TxnType.RELEASE, refId = reservationId.toString())
        journalRepo.insertEntry(txnId, accounts.requireHoldId(), -reservedAmount)
        if (releaseOutcome.returnedToWallet > 0L) {
            journalRepo.insertEntry(txnId, accounts.walletId, releaseOutcome.returnedToWallet)
        }
        if (releaseOutcome.expiredAmount > 0L) {
            val expiredAccountId = accountRepo.ensureSystemAccount(tenantId, AccountKind.EXPIRED)
            journalRepo.insertEntry(txnId, expiredAccountId, releaseOutcome.expiredAmount)
        }
        return txnId
    }

    private fun reconcileOfflineReservation(
        cmd: DebitCommand,
        accounts: LockedCustomerAccounts,
    ): DebitResult? {
        if (!cmd.offline || cmd.originKey == null) return null
        val existingRes = reservationRepo.lockByOriginKey(cmd.tenantId, cmd.customerId, cmd.originKey) ?: return null
        return when (existingRes.status) {
            ReservationStatus.HELD -> {
                val committed = commitLocked(cmd.tenantId, accounts, existingRes, cmd.quantity, cmd.requestId)
                DebitResult(
                    txnId = committed.txnId,
                    debitedFromWallet = committed.committedAmount,
                    addedToArrears = LedgerAmount.ZERO,
                    recognizedMinor = committed.recognizedMinor,
                    walletBalance = committed.walletBalance,
                    arrearsBalance = LedgerAmount(accounts.requireArrearsBalance()),
                    reconciledReservationId = existingRes.id,
                )
            }

            ReservationStatus.COMMITTED -> {
                DebitResult(
                    txnId = null,
                    debitedFromWallet = LedgerAmount.ZERO,
                    addedToArrears = LedgerAmount.ZERO,
                    recognizedMinor = 0L,
                    walletBalance = LedgerAmount(accounts.walletBalance),
                    arrearsBalance = LedgerAmount(accounts.requireArrearsBalance()),
                    reconciledReservationId = existingRes.id,
                )
            }

            ReservationStatus.RELEASED, ReservationStatus.EXPIRED -> {
                null
            }
        }
    }

    private fun consumeLotsForDebit(
        cmd: DebitCommand,
        txnId: UUID,
        walletId: Long,
        currentWallet: Long,
        fromWallet: Long,
    ): Long {
        var remaining = fromWallet
        var totalRecognized = 0L

        for (lot in lotRepo.lockActiveLotsFifo(cmd.tenantId, cmd.customerId)) {
            if (remaining <= 0L) break
            val take = minOf(remaining, lot.available)
            val newConsumed = Math.addExact(lot.consumed, take)
            val (newRec, deltaRev) =
                RevenueRecognition.incrementalRecognizedMinor(
                    paidMinor = lot.paidMinor,
                    previousRecognizedMinor = lot.recognizedMinor,
                    newConsumedMicros = newConsumed,
                    grantedMicros = lot.granted,
                )
            lotRepo.consumeFromAvailable(lot.id, take, newConsumed, newRec)
            lotRepo.insertConsumption(
                LotConsumptionInsert(txnId, lot.id, cmd.feature, take, deltaRev, cmd.occurredAt),
            )
            totalRecognized = Math.addExact(totalRecognized, deltaRev)
            remaining -= take
        }

        check(remaining == 0L) { "$LOT_INVARIANT_BROKEN_PREFIX$remaining micros" }
        accountRepo.updateBalance(walletId, Math.subtractExact(currentWallet, fromWallet))
        journalRepo.insertEntry(txnId, walletId, -fromWallet)
        return totalRecognized
    }

    private fun recordDebitArrears(
        cmd: DebitCommand,
        txnId: UUID,
        accounts: LockedCustomerAccounts,
        toArrears: Long,
    ): Long {
        val newArrears = Math.subtractExact(accounts.requireArrearsBalance(), toArrears)
        val arrearsId = accounts.requireArrearsId()
        accountRepo.updateBalance(arrearsId, newArrears)
        journalRepo.insertEntry(txnId, arrearsId, -toArrears)
        lotRepo.insertArrearsItem(txnId, cmd.tenantId, cmd.customerId, cmd.feature, toArrears, cmd.occurredAt)
        return newArrears
    }

    private fun applyRefundFromAvailable(
        cmd: RefundCommand,
        lot: RefundLotRow,
        walletId: Long,
        currentWallet: Long,
        issuedAccountId: Long,
        txnId: UUID,
    ): Long {
        if (cmd.amount.micros > lot.available) {
            throw InsufficientLotUnitsException(cmd.lotId, RefundSource.AVAILABLE, LedgerAmount(lot.available), cmd.amount)
        }
        lotRepo.applyAvailableRefund(lot.id, cmd.amount.micros, cmd.refundedMinor)
        val newWallet = Math.subtractExact(currentWallet, cmd.amount.micros)
        accountRepo.updateBalance(walletId, newWallet)
        journalRepo.insertEntry(txnId, walletId, -cmd.amount.micros)
        journalRepo.insertEntry(txnId, issuedAccountId, cmd.amount.micros)
        return newWallet
    }

    private fun applyRefundFromExpired(
        cmd: RefundCommand,
        lot: RefundLotRow,
        currentWallet: Long,
        issuedAccountId: Long,
        txnId: UUID,
    ): Long {
        if (lot.refundWindowClosed) {
            throw RefundWindowExpiredException(cmd.lotId)
        }
        if (cmd.amount.micros > lot.expired) {
            throw InsufficientLotUnitsException(cmd.lotId, RefundSource.EXPIRED, LedgerAmount(lot.expired), cmd.amount)
        }
        lotRepo.applyExpiredRefund(lot.id, cmd.amount.micros, cmd.refundedMinor)
        val expiredAccountId = accountRepo.ensureSystemAccount(cmd.tenantId, AccountKind.EXPIRED)
        journalRepo.insertEntry(txnId, expiredAccountId, -cmd.amount.micros)
        journalRepo.insertEntry(txnId, issuedAccountId, cmd.amount.micros)
        return currentWallet
    }

    private fun adjustPositive(
        cmd: AdjustCommand,
        accounts: LockedCustomerAccounts,
        issuedAccountId: Long,
    ): AdjustResult {
        val amt = cmd.delta.micros
        val txnId = journalRepo.insertTxn(cmd.tenantId, TxnType.ADJUST, actor = cmd.actor, reason = cmd.reason)
        journalRepo.insertEntry(txnId, issuedAccountId, -amt)
        journalRepo.insertEntry(txnId, accounts.walletId, amt)

        val lotId =
            lotRepo.insertLot(
                LotInsertSpec(
                    tenantId = cmd.tenantId,
                    customerId = cmd.customerId,
                    grantedMicros = amt,
                    paidMinor = cmd.paidMinor,
                    expiresAt = cmd.expiresAt,
                    sourceType = LotSourceType.ADJUST,
                    sourceRef = cmd.reason,
                ),
            )
        val walletAfterAdd = Math.addExact(accounts.walletBalance, amt)
        accountRepo.updateBalance(accounts.walletId, walletAfterAdd)

        val settlement =
            settleArrearsFromLot(
                SettlementContext(
                    tenantId = cmd.tenantId,
                    customerId = cmd.customerId,
                    accounts = accounts,
                    walletBalance = walletAfterAdd,
                    lotId = lotId,
                    lotGrantedMicros = amt,
                    lotPaidMinor = cmd.paidMinor,
                ),
            )

        return AdjustResult(
            txnId = txnId,
            createdLotId = lotId,
            settledArrears = LedgerAmount(settlement.settledMicros),
            walletBalance = LedgerAmount(settlement.walletBalance),
            arrearsBalance = LedgerAmount(settlement.arrearsBalance),
        )
    }

    private fun adjustNegative(
        cmd: AdjustCommand,
        accounts: LockedCustomerAccounts,
        issuedAccountId: Long,
    ): AdjustResult {
        val mag = Math.negateExact(cmd.delta.micros)
        val expiredSum = expireOverdueLots(cmd.tenantId, cmd.customerId, accounts.walletId)
        val currentWallet = Math.subtractExact(accounts.walletBalance, expiredSum)
        if (currentWallet < mag) {
            throw InsufficientBalanceException(LedgerAmount(currentWallet), LedgerAmount(mag))
        }

        var remaining = mag
        for (lot in lotRepo.lockActiveLotsFifo(cmd.tenantId, cmd.customerId)) {
            if (remaining <= 0L) break
            val take = minOf(remaining, lot.available)
            lotRepo.deductAvailableAsRefunded(lot.id, take)
            remaining -= take
        }
        check(remaining == 0L) { "$LOT_INVARIANT_BROKEN_PREFIX$remaining micros" }

        val newWallet = Math.subtractExact(currentWallet, mag)
        accountRepo.updateBalance(accounts.walletId, newWallet)
        val txnId = journalRepo.insertTxn(cmd.tenantId, TxnType.ADJUST, actor = cmd.actor, reason = cmd.reason)
        journalRepo.insertEntry(txnId, accounts.walletId, -mag)
        journalRepo.insertEntry(txnId, issuedAccountId, mag)

        val currentArrears = accounts.arrearsBalance ?: 0L
        return AdjustResult(
            txnId = txnId,
            createdLotId = null,
            settledArrears = LedgerAmount.ZERO,
            walletBalance = LedgerAmount(newWallet),
            arrearsBalance = LedgerAmount(currentArrears),
        )
    }

    private fun settleArrearsFromLot(ctx: SettlementContext): ArrearsSettlement {
        var currentWallet = ctx.walletBalance
        var arrearsBalance = ctx.accounts.requireArrearsBalance()
        if (arrearsBalance >= 0L) {
            return ArrearsSettlement(0L, currentWallet, arrearsBalance)
        }

        val arrearsId = ctx.accounts.requireArrearsId()
        var lotAvailable = ctx.lotGrantedMicros
        var lotConsumed = 0L
        var lotRecognized = 0L
        var totalSettled = 0L

        for (item in lotRepo.lockUnsettledArrears(ctx.tenantId, ctx.customerId)) {
            if (lotAvailable <= 0L) break
            val pay = minOf(lotAvailable, item.amount - item.settled)
            lotRepo.incrementArrearsSettled(item.txnId, pay)

            lotAvailable -= pay
            lotConsumed = Math.addExact(lotConsumed, pay)
            val (newRec, deltaRev) =
                RevenueRecognition.incrementalRecognizedMinor(
                    paidMinor = ctx.lotPaidMinor,
                    previousRecognizedMinor = lotRecognized,
                    newConsumedMicros = lotConsumed,
                    grantedMicros = ctx.lotGrantedMicros,
                )
            lotRecognized = newRec

            val settleTxnId = journalRepo.insertTxn(ctx.tenantId, TxnType.SETTLE, refId = item.txnId.toString())
            journalRepo.insertEntry(settleTxnId, ctx.accounts.walletId, -pay)
            journalRepo.insertEntry(settleTxnId, arrearsId, pay)
            lotRepo.insertConsumption(
                LotConsumptionInsert(settleTxnId, ctx.lotId, item.feature, pay, deltaRev, item.occurredAt),
            )

            currentWallet = Math.subtractExact(currentWallet, pay)
            arrearsBalance = Math.addExact(arrearsBalance, pay)
            totalSettled = Math.addExact(totalSettled, pay)
        }

        if (totalSettled > 0L) {
            lotRepo.updateAfterSettlement(ctx.lotId, lotAvailable, lotConsumed, lotRecognized)
            accountRepo.updateBalance(ctx.accounts.walletId, currentWallet)
            accountRepo.updateBalance(arrearsId, arrearsBalance)
        }

        return ArrearsSettlement(totalSettled, currentWallet, arrearsBalance)
    }

    private fun expireOverdueLots(
        tenantId: UUID,
        customerId: String,
        walletId: Long,
    ): Long {
        val overdue = lotRepo.lockOverdueLots(tenantId, customerId)
        if (overdue.isEmpty()) return 0L

        var totalExpired = 0L
        for ((lotId, avail) in overdue) {
            lotRepo.markLotExpired(lotId)
            totalExpired = Math.addExact(totalExpired, avail)
        }

        accountRepo.addBalance(walletId, -totalExpired)
        val expiredAccountId = accountRepo.ensureSystemAccount(tenantId, AccountKind.EXPIRED)
        val txnId = journalRepo.insertTxn(tenantId, TxnType.EXPIRE, refId = customerId)
        journalRepo.insertEntry(txnId, walletId, -totalExpired)
        journalRepo.insertEntry(txnId, expiredAccountId, totalExpired)
        return totalExpired
    }

    private data class HoldReleaseOutcome(
        val releasedByLot: Map<UUID, Long>,
        val returnedToWallet: Long,
        val expiredAmount: Long,
    )

    private data class ConsumedLotSlice(
        val lotId: UUID,
        val usedMicros: Long,
        val revenueMinor: Long,
    )

    private data class SettlementContext(
        val tenantId: UUID,
        val customerId: String,
        val accounts: LockedCustomerAccounts,
        val walletBalance: Long,
        val lotId: UUID,
        val lotGrantedMicros: Long,
        val lotPaidMinor: Long,
    )

    private data class ArrearsSettlement(
        val settledMicros: Long,
        val walletBalance: Long,
        val arrearsBalance: Long,
    )

    companion object {
        private const val LOT_INVARIANT_BROKEN_PREFIX =
            "Ledger invariant broken: wallet had sufficient balance but active lots lacked "
    }
}
