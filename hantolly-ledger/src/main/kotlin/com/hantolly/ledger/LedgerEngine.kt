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
                settleArrearsIfEligible(
                    settleArrearsFirst = cmd.settleArrearsFirst,
                    ctx =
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
                accounts = accounts,
                res = res,
                quantityActual = cmd.quantityActual,
                requestId = cmd.requestId,
                coverage = ShortfallCoverage(cmd.shortfallLimit.micros, cmd.overrunPolicy, offline = false),
                occurredAt = null,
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

            val coverage = ShortfallCoverage(cmd.shortfallLimit.micros, cmd.overrunPolicy, cmd.offline)
            val split = splitCharge(cmd.tenantId, cmd.customerId, currentWallet, required.micros, coverage)
            val txnId =
                if (split.collected > 0L) {
                    journalRepo.insertTxn(cmd.tenantId, TxnType.DEBIT, refId = cmd.requestId ?: cmd.originKey)
                } else {
                    null
                }
            if (txnId != null) {
                val consumedAccountId = accountRepo.ensureSystemAccount(cmd.tenantId, AccountKind.CONSUMED, cmd.feature)
                journalRepo.insertEntry(txnId, consumedAccountId, split.collected)
            }
            val applied =
                applyCharge(
                    target = ChargeTarget(cmd.tenantId, cmd.customerId, cmd.feature, cmd.occurredAt, txnId, reservationId = null),
                    accounts = accounts,
                    currentWallet = currentWallet,
                    split = split,
                )

            DebitResult(
                txnId = txnId,
                debitedFromWallet = LedgerAmount(split.fromWallet),
                addedToArrears = LedgerAmount(split.toArrears),
                recognizedMinor = applied.recognizedMinor,
                walletBalance = LedgerAmount(Math.subtractExact(currentWallet, split.fromWallet)),
                arrearsBalance = LedgerAmount(applied.arrearsBalance),
                uncollected = LedgerAmount(split.uncollected),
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
                lockArrears = true,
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
        accounts: LockedCustomerAccounts,
        res: ReservationRow,
        quantityActual: Long?,
        requestId: String?,
        coverage: ShortfallCoverage,
        occurredAt: Instant?,
    ): CommitResult {
        val qtyActual = quantityActual ?: res.quantity
        val actualAmt = Math.multiplyExact(qtyActual, res.unitPrice)
        val fromHold = minOf(actualAmt, res.amount)
        val releaseAmt = Math.subtractExact(res.amount, fromHold)
        val overflow = Math.subtractExact(actualAmt, fromHold)
        val holds = reservationRepo.findLotHolds(res.id)
        val lockedLots = lotRepo.lockLotsById(holds.map { it.lotId })

        // Release excess in reverse hold_order (latest-expiring lot first)
        val releaseOutcome = releaseLotHolds(holds.asReversed(), lockedLots, releaseAmt)
        val consumptions = consumeRemainingHolds(holds, lockedLots, releaseOutcome.releasedByLot)
        val heldRecognized = consumptions.sumOf { it.revenueMinor }

        var walletBalance = Math.addExact(accounts.walletBalance, releaseOutcome.returnedToWallet)
        if (res.amount > 0L) {
            accountRepo.addBalance(accounts.requireHoldId(), -res.amount)
        }
        if (releaseOutcome.returnedToWallet > 0L) {
            accountRepo.updateBalance(accounts.walletId, walletBalance)
        }

        // Usage beyond the reservation: Wallet first, then the shortfall limit, then the overrun policy (ADR-0008)
        val split =
            if (overflow > 0L) {
                walletBalance = Math.subtractExact(walletBalance, expireOverdueLots(res.tenantId, res.customerId, accounts.walletId))
                splitCharge(res.tenantId, res.customerId, walletBalance, overflow, coverage)
            } else {
                ChargeSplit.NONE
            }

        val commitTxnId =
            if (res.amount > 0L) {
                recordCommitJournal(res, accounts, fromHold, split.collected, releaseOutcome, consumptions)
            } else {
                null
            }
        val applied =
            applyCharge(
                target = ChargeTarget(res.tenantId, res.customerId, res.feature, occurredAt, commitTxnId, res.id),
                accounts = accounts,
                currentWallet = walletBalance,
                split = split,
            )

        val charged = Math.addExact(fromHold, split.collected)
        reservationRepo.markFinalized(res.id, ReservationStatus.COMMITTED, charged, requestId)

        return CommitResult(
            txnId = commitTxnId,
            committedAmount = LedgerAmount(charged),
            releasedAmount = LedgerAmount(releaseAmt),
            recognizedMinor = Math.addExact(heldRecognized, applied.recognizedMinor),
            walletBalance = LedgerAmount(Math.subtractExact(walletBalance, split.fromWallet)),
            overflowFromWallet = LedgerAmount(split.fromWallet),
            addedToArrears = LedgerAmount(split.toArrears),
            uncollected = LedgerAmount(split.uncollected),
            arrearsBalance = LedgerAmount(applied.arrearsBalance),
        )
    }

    /** Splits a charge into Wallet, Arrears by reason, and uncollected usage without touching any row. */
    private fun splitCharge(
        tenantId: UUID,
        customerId: String,
        currentWallet: Long,
        required: Long,
        coverage: ShortfallCoverage,
    ): ChargeSplit {
        val fromWallet = minOf(maxOf(currentWallet, 0L), required)
        var rest = Math.subtractExact(required, fromWallet)
        if (rest == 0L) return ChargeSplit(fromWallet, emptyList(), 0L)
        if (coverage.offline) return ChargeSplit(fromWallet, listOf(ArrearsReason.OUTAGE to rest), 0L)

        val items = mutableListOf<Pair<ArrearsReason, Long>>()
        val outstanding = lotRepo.sumOutstandingNonOutageArrears(tenantId, customerId)
        val headroom = maxOf(0L, Math.subtractExact(coverage.shortfallLimit, outstanding))
        val shortfall = minOf(rest, headroom)
        if (shortfall > 0L) {
            items += ArrearsReason.SHORTFALL to shortfall
            rest -= shortfall
        }
        if (rest > 0L && coverage.overrunPolicy == OverrunPolicy.KEEP_AS_ARREARS) {
            items += ArrearsReason.OVERRUN to rest
            rest = 0L
        }
        return ChargeSplit(fromWallet, items, rest)
    }

    /** Applies a [ChargeSplit]: consumes Wallet lots FIFO, books Arrears items, and records uncollected usage. */
    private fun applyCharge(
        target: ChargeTarget,
        accounts: LockedCustomerAccounts,
        currentWallet: Long,
        split: ChargeSplit,
    ): AppliedCharge {
        val recognized =
            if (split.fromWallet > 0L) {
                consumeWalletLots(target, accounts.walletId, currentWallet, split.fromWallet)
            } else {
                0L
            }
        var arrearsBalance = accounts.requireArrearsBalance()
        if (split.toArrears > 0L) {
            val txnId = checkNotNull(target.txnId) { "Arrears require a journal transaction" }
            arrearsBalance = Math.subtractExact(arrearsBalance, split.toArrears)
            val arrearsId = accounts.requireArrearsId()
            accountRepo.updateBalance(arrearsId, arrearsBalance)
            journalRepo.insertEntry(txnId, arrearsId, -split.toArrears)
            for ((reason, amount) in split.arrears) {
                lotRepo.insertArrearsItem(txnId, target.tenantId, target.customerId, target.feature, amount, reason, target.occurredAt)
            }
        }
        if (split.uncollected > 0L) {
            lotRepo.insertUncollected(
                tenantId = target.tenantId,
                customerId = target.customerId,
                feature = target.feature,
                txnId = target.txnId,
                reservationId = target.reservationId,
                amount = split.uncollected,
                occurredAt = target.occurredAt,
            )
        }
        return AppliedCharge(recognized, arrearsBalance)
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
        res: ReservationRow,
        accounts: LockedCustomerAccounts,
        fromHold: Long,
        overflowCollected: Long,
        releaseOutcome: HoldReleaseOutcome,
        consumptions: List<ConsumedLotSlice>,
    ): UUID {
        val tenantId = res.tenantId
        val txnId = journalRepo.insertTxn(tenantId, TxnType.COMMIT, refId = res.id.toString())
        journalRepo.insertEntry(txnId, accounts.requireHoldId(), -res.amount)
        val consumedTotal = Math.addExact(fromHold, overflowCollected)
        if (consumedTotal > 0L) {
            val consumedAccountId = accountRepo.ensureSystemAccount(tenantId, AccountKind.CONSUMED, res.feature)
            journalRepo.insertEntry(txnId, consumedAccountId, consumedTotal)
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
                val committed =
                    commitLocked(
                        accounts = accounts,
                        res = existingRes,
                        quantityActual = cmd.quantity,
                        requestId = cmd.requestId,
                        coverage = ShortfallCoverage(cmd.shortfallLimit.micros, cmd.overrunPolicy, offline = true),
                        occurredAt = cmd.occurredAt,
                    )
                DebitResult(
                    txnId = committed.txnId,
                    debitedFromWallet = LedgerAmount(Math.subtractExact(committed.committedAmount.micros, committed.addedToArrears.micros)),
                    addedToArrears = committed.addedToArrears,
                    recognizedMinor = committed.recognizedMinor,
                    walletBalance = committed.walletBalance,
                    arrearsBalance = committed.arrearsBalance,
                    reconciledReservationId = existingRes.id,
                    uncollected = committed.uncollected,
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

    private fun consumeWalletLots(
        target: ChargeTarget,
        walletId: Long,
        currentWallet: Long,
        fromWallet: Long,
    ): Long {
        val txnId = checkNotNull(target.txnId) { "Wallet consumption requires a journal transaction" }
        var remaining = fromWallet
        var totalRecognized = 0L

        for (lot in lotRepo.lockActiveLotsFifo(target.tenantId, target.customerId)) {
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
                LotConsumptionInsert(txnId, lot.id, target.feature, take, deltaRev, target.occurredAt),
            )
            totalRecognized = Math.addExact(totalRecognized, deltaRev)
            remaining -= take
        }

        check(remaining == 0L) { "$LOT_INVARIANT_BROKEN_PREFIX$remaining micros" }
        accountRepo.updateBalance(walletId, Math.subtractExact(currentWallet, fromWallet))
        journalRepo.insertEntry(txnId, walletId, -fromWallet)
        return totalRecognized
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
            settleArrearsIfEligible(
                settleArrearsFirst = cmd.settleArrearsFirst,
                ctx =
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

    /**
     * Next-grant offset (ADR-0008): only a paid lot settles Arrears, and only when the customer's
     * settlement method is next-grant offset. Free lots such as promotions never erase Arrears.
     */
    private fun settleArrearsIfEligible(
        settleArrearsFirst: Boolean,
        ctx: SettlementContext,
    ): ArrearsSettlement =
        if (settleArrearsFirst && ctx.lotPaidMinor > 0L) {
            settleArrearsFromLot(ctx)
        } else {
            ArrearsSettlement(0L, ctx.walletBalance, ctx.accounts.requireArrearsBalance())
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
            lotRepo.incrementArrearsSettled(item.id, pay)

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

    private data class ShortfallCoverage(
        val shortfallLimit: Long,
        val overrunPolicy: OverrunPolicy,
        val offline: Boolean,
    )

    private data class ChargeSplit(
        val fromWallet: Long,
        val arrears: List<Pair<ArrearsReason, Long>>,
        val uncollected: Long,
    ) {
        val toArrears: Long = arrears.sumOf { it.second }
        val collected: Long = Math.addExact(fromWallet, toArrears)

        companion object {
            val NONE = ChargeSplit(0L, emptyList(), 0L)
        }
    }

    private data class ChargeTarget(
        val tenantId: UUID,
        val customerId: String,
        val feature: String,
        val occurredAt: Instant?,
        val txnId: UUID?,
        val reservationId: UUID?,
    )

    private data class AppliedCharge(
        val recognizedMinor: Long,
        val arrearsBalance: Long,
    )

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
