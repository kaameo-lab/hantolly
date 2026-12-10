// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: AGPL-3.0-only

package com.hantolly.ledger

import java.time.Instant
import java.util.UUID

data class GrantCommand(
    val tenantId: Long,
    val customerId: String,
    val amount: LedgerAmount,
    val paidMinor: Long,
    val expiresAt: Instant? = null,
    val sourceType: LotSourceType,
    val sourceRef: String? = null,
) {
    init {
        require(amount.micros > 0) { "Grant amount must be positive" }
        require(paidMinor >= 0) { "paidMinor must be non-negative" }
    }
}

data class GrantResult(
    val txnId: Long,
    val lotId: Long,
    val settledArrears: LedgerAmount,
    val walletBalance: LedgerAmount,
    val arrearsBalance: LedgerAmount,
)

data class ReserveCommand(
    val tenantId: Long,
    val customerId: String,
    val feature: String,
    val idemKey: String,
    val quantity: Long,
    val unitPrice: LedgerAmount,
    val priceFrom: Instant,
    val ttlSeconds: Long = 600L,
) {
    init {
        require(quantity > 0) { "quantity must be positive" }
        require(unitPrice.micros >= 0) { "unitPrice must be non-negative" }
        require(ttlSeconds > 0) { "ttlSeconds must be positive" }
    }
}

data class ReserveResult(
    val reservationId: UUID,
    val reservedAmount: LedgerAmount,
    val priceFrom: Instant,
    val walletBalance: LedgerAmount,
    val expiresAt: Instant,
)

data class CommitCommand(
    val tenantId: Long,
    val reservationId: UUID,
    val quantityActual: Long? = null,
    val requestId: String? = null,
)

data class CommitResult(
    val txnId: Long?,
    val committedAmount: LedgerAmount,
    val releasedAmount: LedgerAmount,
    val recognizedMinor: Long,
    val walletBalance: LedgerAmount,
)

data class ReleaseCommand(
    val tenantId: Long,
    val reservationId: UUID,
    val markExpired: Boolean = false,
)

data class ReleaseResult(
    val txnId: Long?,
    val returnedToWallet: LedgerAmount,
    val expiredAmount: LedgerAmount,
    val walletBalance: LedgerAmount,
)

data class BalanceSnapshot(
    val customerId: String,
    val wallet: LedgerAmount,
    val held: LedgerAmount,
    val arrears: LedgerAmount,
    val lots: List<LedgerLot>,
)
