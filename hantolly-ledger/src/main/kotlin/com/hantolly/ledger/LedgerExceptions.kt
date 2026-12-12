package com.hantolly.ledger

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

class ExceedsReservedQuantityException(
    val reservedQuantity: Long,
    val actualQuantity: Long,
) : LedgerException("Actual quantity $actualQuantity exceeds reserved quantity $reservedQuantity")

class PriceNotFoundException(
    val feature: String,
) : LedgerException("No effective price configured for feature '$feature'")

class IdempotencyConflictException(
    val key: String,
) : LedgerException("Idempotency key '$key' was already used with a different request")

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
