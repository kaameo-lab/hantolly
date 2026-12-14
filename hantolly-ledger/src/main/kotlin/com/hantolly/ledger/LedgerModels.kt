package com.hantolly.ledger

import com.hantolly.core.LedgerAmount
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

    /** Created by a manual settlement or a period-end charge to pay existing Arrears. */
    POSTPAID,
}

enum class ReservationStatus {
    HELD,
    COMMITTED,
    RELEASED,
    EXPIRED,
}

/** What happens to an Overrun: usage from started work beyond the Wallet and allowed Arrears (ADR-0008). */
enum class OverrunPolicy {
    /** Record it as uncollected usage outside the journal; the tenant absorbs it. */
    WRITE_OFF,

    /** Keep it as Arrears so the work can finish and the customer pays later. */
    KEEP_AS_ARREARS,
}

enum class ArrearsReason {
    /** Usage let through while Hantolly was unreachable. Not counted against the shortfall limit. */
    OUTAGE,

    /** Usage the shortfall policy allowed, up to its limit. */
    SHORTFALL,

    /** Overrun kept by [OverrunPolicy.KEEP_AS_ARREARS]. Counts toward the limit and may exceed it. */
    OVERRUN,
}

enum class RefundSource {
    AVAILABLE,
    EXPIRED,
}

data class LedgerLot(
    val id: UUID,
    val tenantId: UUID,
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
