package com.hantolly.ledger

import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

/**
 * Unit-agnostic double-entry ledger engine backed by PostgreSQL and Spring JdbcClient.
 *
 * Deadlock-free lock order enforced on every mutating operation:
 * 1. account(WALLET:{customer}) FOR UPDATE
 * 2. account(HOLD:{customer}) FOR UPDATE (when needed)
 * 3. account(ARREARS:{customer}) FOR UPDATE (when needed)
 * 4. reservation FOR UPDATE (when needed)
 * 5. ledger_lot / arrears_item FOR UPDATE (deterministic order)
 */
class LedgerEngine(
    private val jdbc: JdbcClient,
    transactionManager: PlatformTransactionManager,
) {
    private val readCommittedTx =
        TransactionTemplate(transactionManager).apply {
            isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRED
        }

    fun grant(cmd: GrantCommand): GrantResult =
        readCommittedTx.execute {
            val accounts =
                ensureAndLockCustomerAccounts(
                    tenantId = cmd.tenantId,
                    customerId = cmd.customerId,
                    lockHold = false,
                    lockArrears = true,
                )
            val issuedAccountId = ensureSystemAccount(cmd.tenantId, AccountKind.ISSUED, null)

            val grantTxnId =
                insertJournalTxn(
                    tenantId = cmd.tenantId,
                    type = TxnType.GRANT,
                    refId = cmd.sourceRef,
                )
            insertJournalEntry(grantTxnId, issuedAccountId, -cmd.amount.micros)
            insertJournalEntry(grantTxnId, accounts.walletId, cmd.amount.micros)

            var walletBalance = accounts.walletBalance + cmd.amount.micros
            updateAccountBalance(accounts.walletId, walletBalance)

            val lotId = UuidV7.generate()
            jdbc
                .sql(
                    """
                    INSERT INTO ledger_lot (
                      id, tenant_id, customer_id, granted, available, paid_minor, expires_at, source_type, source_ref
                    ) VALUES (
                      :id, :tenantId, :customerId, :granted, :available, :paidMinor, :expiresAt, :sourceType, :sourceRef
                    )
                    """.trimIndent(),
                ).param("id", lotId)
                .param("tenantId", cmd.tenantId)
                .param("customerId", cmd.customerId)
                .param("granted", cmd.amount.micros)
                .param("available", cmd.amount.micros)
                .param("paidMinor", cmd.paidMinor)
                .param("expiresAt", cmd.expiresAt?.let { OffsetDateTime.ofInstant(it, ZoneOffset.UTC) })
                .param("sourceType", cmd.sourceType.name)
                .param("sourceRef", cmd.sourceRef)
                .update()

            var arrearsBalance = accounts.arrearsBalance
            var totalSettled = 0L

            if (arrearsBalance < 0L) {
                var lotAvailable = cmd.amount.micros
                var lotConsumed = 0L
                var lotRecognized = 0L

                val unsettled =
                    jdbc
                        .sql(
                            """
                            SELECT txn_id, feature, amount, settled, occurred_at
                              FROM arrears_item
                             WHERE tenant_id = :tenantId AND customer_id = :customerId AND settled < amount
                             ORDER BY txn_id ASC
                             FOR UPDATE
                            """.trimIndent(),
                        ).param("tenantId", cmd.tenantId)
                        .param("customerId", cmd.customerId)
                        .query { rs, _ ->
                            ArrearsRow(
                                txnId = rs.getObject("txn_id", UUID::class.java),
                                feature = rs.getString("feature"),
                                amount = rs.getLong("amount"),
                                settled = rs.getLong("settled"),
                                occurredAt = rs.getTimestamp("occurred_at").toInstant(),
                            )
                        }.list()

                for (item in unsettled) {
                    if (lotAvailable <= 0L) break
                    val remaining = item.amount - item.settled
                    val pay = minOf(lotAvailable, remaining)

                    jdbc
                        .sql("UPDATE arrears_item SET settled = settled + :pay WHERE txn_id = :txnId")
                        .param("pay", pay)
                        .param("txnId", item.txnId)
                        .update()

                    lotAvailable -= pay
                    lotConsumed += pay
                    val (newRec, deltaRev) =
                        RevenueRecognition.incrementalRecognizedMinor(
                            paidMinor = cmd.paidMinor,
                            previousRecognizedMinor = lotRecognized,
                            newConsumedMicros = lotConsumed,
                            grantedMicros = cmd.amount.micros,
                        )
                    lotRecognized = newRec

                    val settleTxnId =
                        insertJournalTxn(
                            tenantId = cmd.tenantId,
                            type = TxnType.SETTLE,
                            refId = item.txnId.toString(),
                        )
                    insertJournalEntry(settleTxnId, accounts.walletId, -pay)
                    insertJournalEntry(settleTxnId, accounts.arrearsId, pay)

                    walletBalance -= pay
                    arrearsBalance += pay
                    totalSettled += pay

                    jdbc
                        .sql(
                            """
                            INSERT INTO lot_consumption (txn_id, lot_id, feature, amount, revenue_minor, occurred_at)
                            VALUES (:txnId, :lotId, :feature, :amount, :revenueMinor, :occurredAt)
                            """.trimIndent(),
                        ).param("txnId", settleTxnId)
                        .param("lotId", lotId)
                        .param("feature", item.feature)
                        .param("amount", pay)
                        .param("revenueMinor", deltaRev)
                        .param("occurredAt", OffsetDateTime.ofInstant(item.occurredAt, ZoneOffset.UTC))
                        .update()
                }

                if (totalSettled > 0L) {
                    jdbc
                        .sql(
                            """
                            UPDATE ledger_lot
                               SET available = :available, consumed = :consumed, recognized_minor = :recognized
                             WHERE id = :lotId
                            """.trimIndent(),
                        ).param("available", lotAvailable)
                        .param("consumed", lotConsumed)
                        .param("recognized", lotRecognized)
                        .param("lotId", lotId)
                        .update()

                    updateAccountBalance(accounts.walletId, walletBalance)
                    updateAccountBalance(accounts.arrearsId, arrearsBalance)
                }
            }

            jdbc
                .sql(
                    """
                    INSERT INTO outbox (tenant_id, topic, payload)
                    VALUES (:tenantId, 'credit.granted', CAST(:payload AS jsonb))
                    """.trimIndent(),
                ).param("tenantId", cmd.tenantId)
                .param(
                    "payload",
                    """{"txn_id":"$grantTxnId","lot_id":"$lotId","customer_id":"${escapeJson(
                        cmd.customerId,
                    )}","amount":${cmd.amount.micros}}""",
                ).update()

            GrantResult(
                txnId = grantTxnId,
                lotId = lotId,
                settledArrears = LedgerAmount(totalSettled),
                walletBalance = LedgerAmount(walletBalance),
                arrearsBalance = LedgerAmount(arrearsBalance),
            )
        }

    fun reserve(cmd: ReserveCommand): ReserveResult =
        readCommittedTx.execute {
            val accounts =
                ensureAndLockCustomerAccounts(
                    tenantId = cmd.tenantId,
                    customerId = cmd.customerId,
                    lockHold = true,
                    lockArrears = false,
                )

            val expiredSum = expireOverdueLots(cmd.tenantId, cmd.customerId, accounts.walletId)
            val currentWallet = accounts.walletBalance - expiredSum
            val required = cmd.unitPrice * cmd.quantity

            val reservationId = UuidV7.generate()
            val expiresAt =
                jdbc
                    .sql("SELECT now() + (:ttl || ' seconds')::interval AS exp")
                    .param("ttl", cmd.ttlSeconds)
                    .query(Timestamp::class.java)
                    .single()
                    .toInstant()

            if (required.micros > 0L) {
                val updated =
                    jdbc
                        .sql(
                            """
                            UPDATE account
                               SET balance = balance - :amount
                             WHERE id = :walletId AND balance >= :amount
                            """.trimIndent(),
                        ).param("amount", required.micros)
                        .param("walletId", accounts.walletId)
                        .update()

                if (updated == 0) {
                    throw InsufficientBalanceException(
                        available = LedgerAmount(currentWallet),
                        required = required,
                    )
                }

                jdbc
                    .sql("UPDATE account SET balance = balance + :amount WHERE id = :holdId")
                    .param("amount", required.micros)
                    .param("holdId", accounts.holdId)
                    .update()
            }

            jdbc
                .sql(
                    """
                    INSERT INTO reservation (
                      id, tenant_id, customer_id, feature, idem_key, quantity, price_from, unit_price, amount, status, expires_at
                    ) VALUES (
                      :id, :tenantId, :customerId, :feature, :idemKey, :quantity, :priceFrom, :unitPrice, :amount, 'HELD', :expiresAt
                    )
                    """.trimIndent(),
                ).param("id", reservationId)
                .param("tenantId", cmd.tenantId)
                .param("customerId", cmd.customerId)
                .param("feature", cmd.feature)
                .param("idemKey", cmd.idemKey)
                .param("quantity", cmd.quantity)
                .param("priceFrom", OffsetDateTime.ofInstant(cmd.priceFrom, ZoneOffset.UTC))
                .param("unitPrice", cmd.unitPrice.micros)
                .param("amount", required.micros)
                .param("expiresAt", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .update()

            if (required.micros > 0L) {
                val activeLots =
                    jdbc
                        .sql(
                            """
                            SELECT id, available
                              FROM ledger_lot
                             WHERE tenant_id = :tenantId
                               AND customer_id = :customerId
                               AND available > 0
                               AND (expires_at IS NULL OR expires_at > now())
                             ORDER BY expires_at NULLS LAST, id ASC
                             FOR UPDATE
                            """.trimIndent(),
                        ).param("tenantId", cmd.tenantId)
                        .param("customerId", cmd.customerId)
                        .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getLong("available") }
                        .list()

                var remaining = required.micros
                var holdOrder = 1
                for ((lotId, avail) in activeLots) {
                    if (remaining <= 0L) break
                    val take = minOf(remaining, avail)
                    jdbc
                        .sql(
                            """
                            UPDATE ledger_lot
                               SET available = available - :take, held = held + :take
                             WHERE id = :lotId
                            """.trimIndent(),
                        ).param("take", take)
                        .param("lotId", lotId)
                        .update()

                    jdbc
                        .sql(
                            """
                            INSERT INTO lot_hold (reservation_id, lot_id, hold_order, amount)
                            VALUES (:resId, :lotId, :holdOrder, :amount)
                            """.trimIndent(),
                        ).param("resId", reservationId)
                        .param("lotId", lotId)
                        .param("holdOrder", holdOrder++)
                        .param("amount", take)
                        .update()

                    remaining -= take
                }

                check(remaining == 0L) {
                    "Ledger invariant broken: wallet had sufficient balance but active lots lacked $remaining micros"
                }

                val txnId =
                    insertJournalTxn(
                        tenantId = cmd.tenantId,
                        type = TxnType.RESERVE,
                        refId = reservationId.toString(),
                    )
                insertJournalEntry(txnId, accounts.walletId, -required.micros)
                insertJournalEntry(txnId, accounts.holdId, required.micros)
            }

            ReserveResult(
                reservationId = reservationId,
                reservedAmount = required,
                priceFrom = cmd.priceFrom,
                walletBalance = LedgerAmount(currentWallet - required.micros),
                expiresAt = expiresAt,
            )
        }

    fun commit(cmd: CommitCommand): CommitResult =
        readCommittedTx.execute {
            val customerId =
                jdbc
                    .sql(
                        "SELECT customer_id FROM reservation WHERE id = :id AND tenant_id = :tenantId",
                    ).param("id", cmd.reservationId)
                    .param("tenantId", cmd.tenantId)
                    .query(String::class.java)
                    .optional()
                    .orElseThrow { ReservationNotFoundException(cmd.reservationId) }

            val accounts =
                ensureAndLockCustomerAccounts(
                    tenantId = cmd.tenantId,
                    customerId = customerId,
                    lockHold = true,
                    lockArrears = false,
                )

            val res =
                jdbc
                    .sql(
                        """
                        SELECT id, feature, quantity, unit_price, amount, status
                          FROM reservation
                         WHERE id = :id AND tenant_id = :tenantId
                         FOR UPDATE
                        """.trimIndent(),
                    ).param("id", cmd.reservationId)
                    .param("tenantId", cmd.tenantId)
                    .query { rs, _ ->
                        ReservationRow(
                            id = rs.getObject("id", UUID::class.java),
                            feature = rs.getString("feature"),
                            quantity = rs.getLong("quantity"),
                            unitPrice = rs.getLong("unit_price"),
                            amount = rs.getLong("amount"),
                            status = ReservationStatus.valueOf(rs.getString("status")),
                        )
                    }.single()

            when (res.status) {
                ReservationStatus.EXPIRED -> {
                    throw ReservationExpiredException(cmd.reservationId)
                }

                ReservationStatus.COMMITTED, ReservationStatus.RELEASED -> {
                    throw ReservationAlreadyFinalizedException(cmd.reservationId, res.status)
                }

                ReservationStatus.HELD -> {
                    Unit
                }
            }

            val qtyActual = cmd.quantityActual ?: res.quantity
            if (qtyActual < 0L || qtyActual > res.quantity) {
                throw ExceedsReservedQuantityException(res.quantity, qtyActual)
            }

            val commitAmt = Math.multiplyExact(qtyActual, res.unitPrice)
            val releaseAmt = res.amount - commitAmt

            val holds =
                jdbc
                    .sql(
                        """
                        SELECT lot_id, hold_order, amount
                          FROM lot_hold
                         WHERE reservation_id = :resId
                         ORDER BY hold_order ASC
                        """.trimIndent(),
                    ).param("resId", cmd.reservationId)
                    .query { rs, _ ->
                        LotHoldRow(
                            lotId = rs.getObject("lot_id", UUID::class.java),
                            holdOrder = rs.getInt("hold_order"),
                            amount = rs.getLong("amount"),
                        )
                    }.list()

            val lockedLots = lockLotsById(holds.map { it.lotId })

            // Release excess in reverse hold_order (latest-expiring lot first)
            val releasedByLot = mutableMapOf<UUID, Long>()
            var remainingRelease = releaseAmt
            var totalReturnedToWallet = 0L
            var totalExpiredOnRelease = 0L

            for (hold in holds.asReversed()) {
                if (remainingRelease <= 0L) break
                val rel = minOf(remainingRelease, hold.amount)
                releasedByLot[hold.lotId] = rel
                remainingRelease -= rel

                val lot = lockedLots.getValue(hold.lotId)
                if (lot.isExpiredNow) {
                    jdbc
                        .sql("UPDATE ledger_lot SET held = held - :rel, expired = expired + :rel WHERE id = :id")
                        .param("rel", rel)
                        .param("id", lot.id)
                        .update()
                    totalExpiredOnRelease += rel
                } else {
                    jdbc
                        .sql("UPDATE ledger_lot SET held = held - :rel, available = available + :rel WHERE id = :id")
                        .param("rel", rel)
                        .param("id", lot.id)
                        .update()
                    totalReturnedToWallet += rel
                }
            }

            // Consume remaining held amount in FIFO hold_order
            val consumptions = mutableListOf<Triple<UUID, Long, Long>>() // lotId, used, deltaRev
            var totalRecognized = 0L

            for (hold in holds) {
                val rel = releasedByLot[hold.lotId] ?: 0L
                val used = hold.amount - rel
                if (used <= 0L) continue

                val lot = lockedLots.getValue(hold.lotId)
                val newConsumed = lot.consumed + used
                val (newRec, deltaRev) =
                    RevenueRecognition.incrementalRecognizedMinor(
                        paidMinor = lot.paidMinor,
                        previousRecognizedMinor = lot.recognizedMinor,
                        newConsumedMicros = newConsumed,
                        grantedMicros = lot.granted,
                    )

                jdbc
                    .sql(
                        """
                        UPDATE ledger_lot
                           SET held = held - :used, consumed = :newConsumed, recognized_minor = :newRec
                         WHERE id = :id
                        """.trimIndent(),
                    ).param("used", used)
                    .param("newConsumed", newConsumed)
                    .param("newRec", newRec)
                    .param("id", lot.id)
                    .update()

                consumptions += Triple(lot.id, used, deltaRev)
                totalRecognized += deltaRev
            }

            val newWalletBalance = accounts.walletBalance + totalReturnedToWallet
            if (res.amount > 0L) {
                jdbc
                    .sql("UPDATE account SET balance = balance - :amt WHERE id = :holdId")
                    .param("amt", res.amount)
                    .param("holdId", accounts.holdId)
                    .update()
            }
            if (totalReturnedToWallet > 0L) {
                updateAccountBalance(accounts.walletId, newWalletBalance)
            }

            var commitTxnId: UUID? = null
            if (res.amount > 0L) {
                val txnId =
                    insertJournalTxn(
                        tenantId = cmd.tenantId,
                        type = TxnType.COMMIT,
                        refId = cmd.reservationId.toString(),
                    )
                commitTxnId = txnId
                insertJournalEntry(txnId, accounts.holdId, -res.amount)
                if (commitAmt > 0L) {
                    val consumedAccountId = ensureSystemAccount(cmd.tenantId, AccountKind.CONSUMED, res.feature)
                    insertJournalEntry(txnId, consumedAccountId, commitAmt)
                }
                if (totalReturnedToWallet > 0L) {
                    insertJournalEntry(txnId, accounts.walletId, totalReturnedToWallet)
                }
                if (totalExpiredOnRelease > 0L) {
                    val expiredAccountId = ensureSystemAccount(cmd.tenantId, AccountKind.EXPIRED, null)
                    insertJournalEntry(txnId, expiredAccountId, totalExpiredOnRelease)
                }

                for ((lotId, used, deltaRev) in consumptions) {
                    jdbc
                        .sql(
                            """
                            INSERT INTO lot_consumption (txn_id, lot_id, feature, amount, revenue_minor, occurred_at)
                            VALUES (:txnId, :lotId, :feature, :amount, :revenueMinor, now())
                            """.trimIndent(),
                        ).param("txnId", txnId)
                        .param("lotId", lotId)
                        .param("feature", res.feature)
                        .param("amount", used)
                        .param("revenueMinor", deltaRev)
                        .update()
                }
            }

            jdbc
                .sql(
                    """
                    UPDATE reservation
                       SET status = 'COMMITTED', committed = :committed, request_id = :reqId
                     WHERE id = :id
                    """.trimIndent(),
                ).param("committed", commitAmt)
                .param("reqId", cmd.requestId)
                .param("id", cmd.reservationId)
                .update()

            CommitResult(
                txnId = commitTxnId,
                committedAmount = LedgerAmount(commitAmt),
                releasedAmount = LedgerAmount(releaseAmt),
                recognizedMinor = totalRecognized,
                walletBalance = LedgerAmount(newWalletBalance),
            )
        }

    fun release(cmd: ReleaseCommand): ReleaseResult =
        readCommittedTx.execute {
            val customerId =
                jdbc
                    .sql(
                        "SELECT customer_id FROM reservation WHERE id = :id AND tenant_id = :tenantId",
                    ).param("id", cmd.reservationId)
                    .param("tenantId", cmd.tenantId)
                    .query(String::class.java)
                    .optional()
                    .orElseThrow { ReservationNotFoundException(cmd.reservationId) }

            val accounts =
                ensureAndLockCustomerAccounts(
                    tenantId = cmd.tenantId,
                    customerId = customerId,
                    lockHold = true,
                    lockArrears = false,
                )

            val res =
                jdbc
                    .sql(
                        """
                        SELECT id, feature, quantity, unit_price, amount, status
                          FROM reservation
                         WHERE id = :id AND tenant_id = :tenantId
                         FOR UPDATE
                        """.trimIndent(),
                    ).param("id", cmd.reservationId)
                    .param("tenantId", cmd.tenantId)
                    .query { rs, _ ->
                        ReservationRow(
                            id = rs.getObject("id", UUID::class.java),
                            feature = rs.getString("feature"),
                            quantity = rs.getLong("quantity"),
                            unitPrice = rs.getLong("unit_price"),
                            amount = rs.getLong("amount"),
                            status = ReservationStatus.valueOf(rs.getString("status")),
                        )
                    }.single()

            when (res.status) {
                ReservationStatus.EXPIRED -> {
                    throw ReservationExpiredException(cmd.reservationId)
                }

                ReservationStatus.COMMITTED, ReservationStatus.RELEASED -> {
                    throw ReservationAlreadyFinalizedException(cmd.reservationId, res.status)
                }

                ReservationStatus.HELD -> {
                    Unit
                }
            }

            val holds =
                jdbc
                    .sql(
                        """
                        SELECT lot_id, hold_order, amount
                          FROM lot_hold
                         WHERE reservation_id = :resId
                         ORDER BY hold_order ASC
                        """.trimIndent(),
                    ).param("resId", cmd.reservationId)
                    .query { rs, _ ->
                        LotHoldRow(
                            lotId = rs.getObject("lot_id", UUID::class.java),
                            holdOrder = rs.getInt("hold_order"),
                            amount = rs.getLong("amount"),
                        )
                    }.list()

            val lockedLots = lockLotsById(holds.map { it.lotId })

            var toWallet = 0L
            var toExpired = 0L
            for (hold in holds) {
                val lot = lockedLots.getValue(hold.lotId)
                if (lot.isExpiredNow) {
                    jdbc
                        .sql("UPDATE ledger_lot SET held = held - :amt, expired = expired + :amt WHERE id = :id")
                        .param("amt", hold.amount)
                        .param("id", lot.id)
                        .update()
                    toExpired += hold.amount
                } else {
                    jdbc
                        .sql("UPDATE ledger_lot SET held = held - :amt, available = available + :amt WHERE id = :id")
                        .param("amt", hold.amount)
                        .param("id", lot.id)
                        .update()
                    toWallet += hold.amount
                }
            }

            val newWalletBalance = accounts.walletBalance + toWallet
            if (res.amount > 0L) {
                jdbc
                    .sql("UPDATE account SET balance = balance - :amt WHERE id = :holdId")
                    .param("amt", res.amount)
                    .param("holdId", accounts.holdId)
                    .update()
            }
            if (toWallet > 0L) {
                updateAccountBalance(accounts.walletId, newWalletBalance)
            }

            var releaseTxnId: UUID? = null
            if (res.amount > 0L) {
                val txnId =
                    insertJournalTxn(
                        tenantId = cmd.tenantId,
                        type = TxnType.RELEASE,
                        refId = cmd.reservationId.toString(),
                    )
                releaseTxnId = txnId
                insertJournalEntry(txnId, accounts.holdId, -res.amount)
                if (toWallet > 0L) {
                    insertJournalEntry(txnId, accounts.walletId, toWallet)
                }
                if (toExpired > 0L) {
                    val expiredAccountId = ensureSystemAccount(cmd.tenantId, AccountKind.EXPIRED, null)
                    insertJournalEntry(txnId, expiredAccountId, toExpired)
                }
            }

            val targetStatus = if (cmd.markExpired) ReservationStatus.EXPIRED else ReservationStatus.RELEASED
            jdbc
                .sql(
                    """
                    UPDATE reservation
                       SET status = :status, committed = 0
                     WHERE id = :id
                    """.trimIndent(),
                ).param("status", targetStatus.name)
                .param("id", cmd.reservationId)
                .update()

            ReleaseResult(
                txnId = releaseTxnId,
                returnedToWallet = LedgerAmount(toWallet),
                expiredAmount = LedgerAmount(toExpired),
                walletBalance = LedgerAmount(newWalletBalance),
            )
        }

    fun getBalance(
        tenantId: UUID,
        customerId: String,
    ): BalanceSnapshot {
        val balances =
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

        val lots =
            jdbc
                .sql(
                    """
                    SELECT id, tenant_id, customer_id, granted, available, held, consumed, expired, refunded,
                           paid_minor, recognized_minor, refunded_minor, expires_at, source_type, source_ref
                      FROM ledger_lot
                     WHERE tenant_id = :tenantId AND customer_id = :customerId
                       AND (available > 0 OR held > 0)
                     ORDER BY expires_at NULLS LAST, id ASC
                    """.trimIndent(),
                ).param("tenantId", tenantId)
                .param("customerId", customerId)
                .query { rs, _ ->
                    LedgerLot(
                        id = rs.getObject("id", UUID::class.java),
                        tenantId = rs.getObject("tenant_id", UUID::class.java),
                        customerId = rs.getString("customer_id"),
                        granted = LedgerAmount(rs.getLong("granted")),
                        available = LedgerAmount(rs.getLong("available")),
                        held = LedgerAmount(rs.getLong("held")),
                        consumed = LedgerAmount(rs.getLong("consumed")),
                        expired = LedgerAmount(rs.getLong("expired")),
                        refunded = LedgerAmount(rs.getLong("refunded")),
                        paidMinor = rs.getLong("paid_minor"),
                        recognizedMinor = rs.getLong("recognized_minor"),
                        refundedMinor = rs.getLong("refunded_minor"),
                        expiresAt = rs.getTimestamp("expires_at")?.toInstant(),
                        sourceType = LotSourceType.valueOf(rs.getString("source_type")),
                        sourceRef = rs.getString("source_ref"),
                    )
                }.list()

        return BalanceSnapshot(
            customerId = customerId,
            wallet = LedgerAmount(balances[AccountKind.WALLET] ?: 0L),
            held = LedgerAmount(balances[AccountKind.HOLD] ?: 0L),
            arrears = LedgerAmount(balances[AccountKind.ARREARS] ?: 0L),
            lots = lots,
        )
    }

    private fun expireOverdueLots(
        tenantId: UUID,
        customerId: String,
        walletId: Long,
    ): Long {
        val overdue =
            jdbc
                .sql(
                    """
                    SELECT id, available
                      FROM ledger_lot
                     WHERE tenant_id = :tenantId
                       AND customer_id = :customerId
                       AND available > 0
                       AND expires_at <= now()
                     ORDER BY id ASC
                     FOR UPDATE
                    """.trimIndent(),
                ).param("tenantId", tenantId)
                .param("customerId", customerId)
                .query { rs, _ -> rs.getObject("id", UUID::class.java) to rs.getLong("available") }
                .list()

        if (overdue.isEmpty()) return 0L

        var totalExpired = 0L
        for ((lotId, avail) in overdue) {
            jdbc
                .sql("UPDATE ledger_lot SET expired = expired + available, available = 0 WHERE id = :id")
                .param("id", lotId)
                .update()
            totalExpired += avail
        }

        jdbc
            .sql("UPDATE account SET balance = balance - :amt WHERE id = :walletId")
            .param("amt", totalExpired)
            .param("walletId", walletId)
            .update()

        val expiredAccountId = ensureSystemAccount(tenantId, AccountKind.EXPIRED, null)
        val txnId = insertJournalTxn(tenantId = tenantId, type = TxnType.EXPIRE, refId = customerId)
        insertJournalEntry(txnId, walletId, -totalExpired)
        insertJournalEntry(txnId, expiredAccountId, totalExpired)
        return totalExpired
    }

    private fun ensureAndLockCustomerAccounts(
        tenantId: UUID,
        customerId: String,
        lockHold: Boolean,
        lockArrears: Boolean,
    ): LockedCustomerAccounts {
        for (kind in listOf(AccountKind.WALLET, AccountKind.HOLD, AccountKind.ARREARS)) {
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
        val (holdId, holdBal) =
            if (lockHold) {
                lockCustomerAccount(tenantId, AccountKind.HOLD, customerId)
            } else {
                -1L to 0L
            }
        val (arrearsId, arrearsBal) =
            if (lockArrears) {
                lockCustomerAccount(tenantId, AccountKind.ARREARS, customerId)
            } else {
                -1L to 0L
            }
        return LockedCustomerAccounts(walletId, walletBal, holdId, holdBal, arrearsId, arrearsBal)
    }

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

    private fun ensureSystemAccount(
        tenantId: UUID,
        kind: AccountKind,
        ownerRef: String?,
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
                .sql(
                    "SELECT id FROM account WHERE tenant_id = :tenantId AND kind = :kind AND owner_ref IS NULL",
                ).param("tenantId", tenantId)
                .param("kind", kind.name)
                .query(Long::class.java)
                .single()
        } else {
            jdbc
                .sql(
                    "SELECT id FROM account WHERE tenant_id = :tenantId AND kind = :kind AND owner_ref = :ownerRef",
                ).param("tenantId", tenantId)
                .param("kind", kind.name)
                .param("ownerRef", ownerRef)
                .query(Long::class.java)
                .single()
        }
    }

    private fun lockLotsById(lotIds: List<UUID>): Map<UUID, LockedLotRow> {
        if (lotIds.isEmpty()) return emptyMap()
        val distinctIds = lotIds.distinct()
        return jdbc
            .sql(
                """
                SELECT id, granted, consumed, paid_minor, recognized_minor,
                       (expires_at IS NOT NULL AND expires_at <= now()) AS is_expired_now
                  FROM ledger_lot
                 WHERE id IN (:ids)
                 ORDER BY id ASC
                 FOR UPDATE
                """.trimIndent(),
            ).param("ids", distinctIds)
            .query { rs, _ ->
                LockedLotRow(
                    id = rs.getObject("id", UUID::class.java),
                    granted = rs.getLong("granted"),
                    consumed = rs.getLong("consumed"),
                    paidMinor = rs.getLong("paid_minor"),
                    recognizedMinor = rs.getLong("recognized_minor"),
                    isExpiredNow = rs.getBoolean("is_expired_now"),
                )
            }.list()
            .associateBy { it.id }
    }

    private fun updateAccountBalance(
        accountId: Long,
        newBalance: Long,
    ) {
        jdbc
            .sql("UPDATE account SET balance = :balance WHERE id = :id")
            .param("balance", newBalance)
            .param("id", accountId)
            .update()
    }

    private fun insertJournalTxn(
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

    private fun insertJournalEntry(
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

    private fun escapeJson(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")

    private data class LockedCustomerAccounts(
        val walletId: Long,
        val walletBalance: Long,
        val holdId: Long,
        val holdBalance: Long,
        val arrearsId: Long,
        val arrearsBalance: Long,
    )

    private data class ArrearsRow(
        val txnId: UUID,
        val feature: String,
        val amount: Long,
        val settled: Long,
        val occurredAt: Instant,
    )

    private data class ReservationRow(
        val id: UUID,
        val feature: String,
        val quantity: Long,
        val unitPrice: Long,
        val amount: Long,
        val status: ReservationStatus,
    )

    private data class LotHoldRow(
        val lotId: UUID,
        val holdOrder: Int,
        val amount: Long,
    )

    private data class LockedLotRow(
        val id: UUID,
        val granted: Long,
        val consumed: Long,
        val paidMinor: Long,
        val recognizedMinor: Long,
        val isExpiredNow: Boolean,
    )
}
