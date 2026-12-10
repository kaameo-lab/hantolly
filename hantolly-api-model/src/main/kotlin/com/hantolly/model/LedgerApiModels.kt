// SPDX-FileCopyrightText: 2026 Hantolly contributors
// SPDX-License-Identifier: Apache-2.0

package com.hantolly.model

import java.time.OffsetDateTime
import java.util.UUID

data class PriceBookRequest(
    val creditsPerUnit: String,
    val effectiveFrom: OffsetDateTime,
)

data class PriceBookResponse(
    val feature: String,
    val creditsPerUnit: String,
    val effectiveFrom: OffsetDateTime,
)

data class GrantRequest(
    val customerId: String,
    val credits: String,
    val paidKrw: Long,
    val expiresAt: OffsetDateTime? = null,
    val sourceType: String,
    val sourceRef: String? = null,
)

data class GrantResponse(
    val txnId: Long,
    val lotId: Long,
    val settledArrears: String,
    val walletBalance: String,
    val arrearsBalance: String,
)

data class ReserveRequest(
    val customerId: String,
    val feature: String,
    val quantity: Long,
    val ttlSeconds: Long = 600,
)

data class ReserveResponse(
    val reservationId: UUID,
    val reservedCredits: String,
    val priceFrom: OffsetDateTime,
    val walletBalance: String,
    val expiresAt: OffsetDateTime,
)

data class CommitRequest(
    val quantityActual: Long? = null,
    val requestId: String? = null,
)

data class CommitResponse(
    val txnId: Long,
    val committedCredits: String,
    val releasedCredits: String,
    val recognizedKrw: Long,
    val walletBalance: String,
)

data class DebitRequest(
    val customerId: String,
    val feature: String,
    val quantity: Long,
    val originKey: String? = null,
    val offline: Boolean = false,
    val occurredAt: OffsetDateTime? = null,
    val requestId: String? = null,
)

data class RefundRequest(
    val source: String,
    val credits: String,
    val refundedKrw: Long,
    val actor: String,
    val reason: String,
)

data class RefundResponse(
    val txnId: Long,
    val lotId: Long,
    val refundedCredits: String,
    val refundedKrw: Long,
    val walletBalance: String,
)

data class BalanceLotSummary(
    val lotId: Long,
    val available: String,
    val held: String,
    val expiresAt: OffsetDateTime?,
    val sourceType: String,
)

data class BalanceResponse(
    val customerId: String,
    val wallet: String,
    val held: String,
    val arrears: String,
    val lots: List<BalanceLotSummary>,
)
