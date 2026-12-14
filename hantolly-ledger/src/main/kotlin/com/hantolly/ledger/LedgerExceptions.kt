package com.hantolly.ledger

import com.hantolly.core.LedgerAmount
import java.util.UUID

sealed class LedgerException(
    message: String,
) : RuntimeException(message)

class InsufficientBalanceException(
    val available: LedgerAmount,
    val required: LedgerAmount,
) : LedgerException("Available balance ${available.micros} is less than required ${required.micros}")

class ReservationNotFoundException(
    val reservationId: UUID,
) : LedgerException("Reservation not found: $reservationId")

class ReservationExpiredException(
    val reservationId: UUID,
) : LedgerException("Reservation already expired: $reservationId")

class ReservationAlreadyFinalizedException(
    val reservationId: UUID,
    val status: ReservationStatus,
) : LedgerException("Reservation $reservationId already finalized with status $status")

class SettlementExceedsArrearsException(
    val openArrears: LedgerAmount,
    val requested: LedgerAmount,
) : LedgerException("Settlement ${requested.micros} exceeds open arrears ${openArrears.micros}")

class PaymentAlreadySettledException(
    val paymentRef: String,
) : LedgerException("Payment '$paymentRef' has already settled arrears")

class LotNotFoundException(
    val lotId: UUID,
) : LedgerException("Lot not found: $lotId")

class RefundExceedsPaidException(
    val lotId: UUID,
    val maxRefundableMinor: Long,
    val requestedMinor: Long,
) : LedgerException("Refund $requestedMinor exceeds refundable balance $maxRefundableMinor for lot $lotId")

class InsufficientLotUnitsException(
    val lotId: UUID,
    val source: RefundSource,
    val available: LedgerAmount,
    val requested: LedgerAmount,
) : LedgerException("Lot $lotId ($source) has ${available.micros} units, less than requested ${requested.micros}")

class RefundWindowExpiredException(
    val lotId: UUID,
) : LedgerException("Post-expiry refund window (5 years) has closed for lot $lotId")
