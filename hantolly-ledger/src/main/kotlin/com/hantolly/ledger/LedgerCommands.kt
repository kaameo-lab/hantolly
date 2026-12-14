package com.hantolly.ledger

import com.hantolly.core.LedgerAmount
import java.time.Instant
import java.util.UUID

data class GrantCommand(
    val tenantId: UUID,
    val customerId: String,
    val amount: LedgerAmount,
    val paidMinor: Long,
    val expiresAt: Instant? = null,
    val sourceType: LotSourceType,
    val sourceRef: String? = null,
    /**
     * Whether the customer's settlement method is next-grant offset. Required so a caller cannot get
     * offsetting by omission. Even then, only a paid lot
     * ([paidMinor] > 0) settles Arrears; free lots such as promotions never do (ADR-0008).
     */
    val settleArrearsFirst: Boolean,
) {
    init {
        require(amount.micros > 0) { "Grant amount must be positive" }
        require(paidMinor >= 0) { "paidMinor must be non-negative" }
    }
}

data class GrantResult(
    val txnId: UUID,
    val lotId: UUID,
    val settledArrears: LedgerAmount,
    val walletBalance: LedgerAmount,
    val arrearsBalance: LedgerAmount,
)

data class ReserveCommand(
    val tenantId: UUID,
    val customerId: String,
    val feature: String,
    val idemKey: String,
    val quantity: Long,
    val unitPrice: LedgerAmount,
    val priceFrom: Instant,
    val ttlSeconds: Long = 600L,
    /**
     * Shortfall policy: Arrears this reservation may hold beyond the Wallet, counted together with the
     * customer's other non-outage Arrears (open items and other held reservations). Zero means block.
     */
    val shortfallLimit: LedgerAmount = LedgerAmount.ZERO,
) {
    init {
        require(quantity > 0) { "quantity must be positive" }
        require(unitPrice.micros >= 0) { "unitPrice must be non-negative" }
        require(ttlSeconds > 0) { "ttlSeconds must be positive" }
        require(shortfallLimit.micros >= 0) { "shortfallLimit must be non-negative" }
    }
}

data class ReserveResult(
    val reservationId: UUID,
    val reservedAmount: LedgerAmount,
    val priceFrom: Instant,
    val walletBalance: LedgerAmount,
    val expiresAt: Instant,
    /** Part of [reservedAmount] held from Arrears under the shortfall limit. */
    val arrearsHeld: LedgerAmount = LedgerAmount.ZERO,
    val arrearsBalance: LedgerAmount = LedgerAmount.ZERO,
)

data class CommitCommand(
    val tenantId: UUID,
    val reservationId: UUID,
    /** May exceed the reserved quantity; the overflow is charged from the Wallet, then Arrears, then the overrun policy. */
    val quantityActual: Long? = null,
    val requestId: String? = null,
    /** Shortfall policy: Arrears allowed beyond the Wallet, excluding outage Arrears. Zero means block. */
    val shortfallLimit: LedgerAmount = LedgerAmount.ZERO,
    val overrunPolicy: OverrunPolicy = OverrunPolicy.WRITE_OFF,
) {
    init {
        require(quantityActual == null || quantityActual >= 0) { "quantityActual must be non-negative" }
        require(shortfallLimit.micros >= 0) { "shortfallLimit must be non-negative" }
    }
}

data class CommitResult(
    val txnId: UUID?,
    /** Everything the ledger charged: held units used plus overflow covered by the Wallet or Arrears. */
    val committedAmount: LedgerAmount,
    val releasedAmount: LedgerAmount,
    val recognizedMinor: Long,
    val walletBalance: LedgerAmount,
    val overflowFromWallet: LedgerAmount = LedgerAmount.ZERO,
    val addedToArrears: LedgerAmount = LedgerAmount.ZERO,
    val uncollected: LedgerAmount = LedgerAmount.ZERO,
    val arrearsBalance: LedgerAmount = LedgerAmount.ZERO,
)

data class ReleaseCommand(
    val tenantId: UUID,
    val reservationId: UUID,
    val markExpired: Boolean = false,
)

data class ReleaseResult(
    val txnId: UUID?,
    val returnedToWallet: LedgerAmount,
    val expiredAmount: LedgerAmount,
    val walletBalance: LedgerAmount,
)

data class DebitCommand(
    val tenantId: UUID,
    val customerId: String,
    val feature: String,
    val quantity: Long,
    val unitPrice: LedgerAmount,
    val originKey: String? = null,
    val offline: Boolean = false,
    val occurredAt: Instant? = null,
    val requestId: String? = null,
    /** Shortfall policy: Arrears allowed beyond the Wallet, excluding outage Arrears. Zero means block. */
    val shortfallLimit: LedgerAmount = LedgerAmount.ZERO,
    val overrunPolicy: OverrunPolicy = OverrunPolicy.WRITE_OFF,
) {
    init {
        require(quantity > 0) { "quantity must be positive" }
        require(unitPrice.micros >= 0) { "unitPrice must be non-negative" }
        require(shortfallLimit.micros >= 0) { "shortfallLimit must be non-negative" }
    }
}

data class DebitResult(
    val txnId: UUID?,
    val debitedFromWallet: LedgerAmount,
    val addedToArrears: LedgerAmount,
    val recognizedMinor: Long,
    val walletBalance: LedgerAmount,
    val arrearsBalance: LedgerAmount,
    val reconciledReservationId: UUID? = null,
    val uncollected: LedgerAmount = LedgerAmount.ZERO,
)

data class RefundCommand(
    val tenantId: UUID,
    val lotId: UUID,
    val source: RefundSource,
    val amount: LedgerAmount,
    val refundedMinor: Long,
    val actor: String,
    val reason: String,
) {
    init {
        require(amount.micros > 0) { "Refund amount must be positive" }
        require(refundedMinor >= 0) { "refundedMinor must be non-negative" }
        require(actor.isNotBlank()) { "actor must not be blank" }
        require(reason.isNotBlank()) { "reason must not be blank" }
    }
}

data class RefundResult(
    val txnId: UUID,
    val lotId: UUID,
    val refundedAmount: LedgerAmount,
    val refundedMinor: Long,
    val walletBalance: LedgerAmount,
)

data class AdjustCommand(
    val tenantId: UUID,
    val customerId: String,
    val delta: LedgerAmount,
    val paidMinor: Long = 0L,
    val expiresAt: Instant? = null,
    val actor: String,
    val reason: String,
) {
    init {
        require(delta.micros != 0L) { "Adjustment delta must be non-zero" }
        require(paidMinor >= 0) { "paidMinor must be non-negative" }
        require(actor.isNotBlank()) { "actor must not be blank" }
        require(reason.isNotBlank()) { "reason must not be blank" }
    }
}

/** Adjustments correct or gift units; they never settle Arrears. Paying Arrears is [ManualSettlementCommand]'s job. */
data class AdjustResult(
    val txnId: UUID,
    val createdLotId: UUID?,
    val walletBalance: LedgerAmount,
    val arrearsBalance: LedgerAmount,
)

/**
 * A payment the tenant received outside Hantolly (e.g., bank transfer) that pays a customer's Arrears.
 * Creates one POSTPAID lot for [paymentRef] and settles open Arrears from it in FIFO order (ADR-0008).
 */
data class ManualSettlementCommand(
    val tenantId: UUID,
    val customerId: String,
    /** Units of Arrears this payment covers; must not exceed the open Arrears. */
    val amount: LedgerAmount,
    val paidMinor: Long,
    /** The tenant's reference for the payment; each reference settles at most once. */
    val paymentRef: String,
    val actor: String,
) {
    init {
        require(amount.micros > 0) { "Settlement amount must be positive" }
        require(paidMinor > 0) { "paidMinor must be positive for a settlement" }
        require(paymentRef.isNotBlank()) { "paymentRef must not be blank" }
        require(actor.isNotBlank()) { "actor must not be blank" }
    }
}

data class ManualSettlementResult(
    val lotId: UUID,
    val settledArrears: LedgerAmount,
    val arrearsBalance: LedgerAmount,
)

data class BalanceSnapshot(
    val customerId: String,
    val wallet: LedgerAmount,
    val held: LedgerAmount,
    val arrears: LedgerAmount,
    val lots: List<LedgerLot>,
)
