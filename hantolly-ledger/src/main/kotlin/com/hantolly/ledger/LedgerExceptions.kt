// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: AGPL-3.0-only

package com.hantolly.ledger

import java.util.UUID

sealed class LedgerException(message: String) : RuntimeException(message)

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
