// SPDX-FileCopyrightText: 2026 Jinsu Hong
// SPDX-License-Identifier: AGPL-3.0-only

package com.hantolly.ledger

import java.time.Instant
import java.util.UUID

enum class AccountKind {
    ISSUED,
    WALLET,
    HOLD,
    ARREARS,
    CONSUMED,
    EXPIRED,
}

enum class TxnType {
    GRANT,
    RESERVE,
    COMMIT,
    RELEASE,
    DEBIT,
    SETTLE,
    EXPIRE,
    REFUND,
    ADJUST,
}

enum class LotSourceType {
    SUBSCRIPTION,
    TOPUP,
    PROMO,
    CONTRACT,
    ADJUST,
}

enum class ReservationStatus {
    HELD,
    COMMITTED,
    RELEASED,
    EXPIRED,
}

enum class RefundSource {
    AVAILABLE,
    EXPIRED,
}

data class LedgerLot(
    val id: UUID,
    val tenantId: Long,
    val customerId: String,
    val granted: LedgerAmount,
    val available: LedgerAmount,
    val held: LedgerAmount,
    val consumed: LedgerAmount,
    val expired: LedgerAmount,
    val refunded: LedgerAmount,
    val paidMinor: Long,
    val recognizedMinor: Long,
    val refundedMinor: Long,
    val expiresAt: Instant?,
    val sourceType: LotSourceType,
    val sourceRef: String?,
)
