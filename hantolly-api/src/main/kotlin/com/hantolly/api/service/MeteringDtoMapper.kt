package com.hantolly.api.service

import com.hantolly.core.LedgerAmount
import com.hantolly.metering.DisplayExchangeRate
import com.hantolly.metering.LlmUsageEventInput
import com.hantolly.metering.MarginRow
import com.hantolly.metering.RatedNode
import com.hantolly.metering.RevenueEventInput
import com.hantolly.metering.UsageNodeInput
import com.hantolly.metering.UsdMicros
import com.hantolly.model.CreditAmount
import com.hantolly.model.DisplayExchangeRateResponse
import com.hantolly.model.DisplayExchangeRateUpsertRequest
import com.hantolly.model.InvalidAmountException
import com.hantolly.model.LlmUsageItemRequest
import com.hantolly.model.MarginRowResponse
import com.hantolly.model.RatedNodeResponse
import com.hantolly.model.RevenueEventItemRequest
import com.hantolly.model.UsageNodeDto
import com.hantolly.model.UsdMicroAmount
import java.math.BigDecimal
import java.time.ZoneOffset

internal fun UsageNodeDto.toDomain(): UsageNodeInput =
    UsageNodeInput(
        node = node,
        model = model,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        cacheReadTokens = cacheReadTokens,
        cacheWriteTokens = cacheWriteTokens,
        reportedCostUsd = costUsd?.let { UsdMicros(UsdMicroAmount.parse(it).micros) },
    )

internal fun RatedNode.toResponse(): RatedNodeResponse =
    RatedNodeResponse(
        node = node,
        model = model,
        credits = CreditAmount(ratedCredits.micros).toDecimalString(),
        costUsd = UsdMicroAmount(costUsd.micros).toDecimalString(),
        costSource = costSource.name,
        modelPriceVersion = modelPriceEffectiveFrom?.atOffset(ZoneOffset.UTC),
    )

internal fun LlmUsageItemRequest.toDomain(): LlmUsageEventInput =
    LlmUsageEventInput(
        sourceEventId = sourceEventId,
        requestId = requestId,
        customerId = customerId,
        memberId = memberId,
        feature = feature,
        node = node,
        tags = tags,
        model = model,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        cacheReadTokens = cacheReadTokens,
        cacheWriteTokens = cacheWriteTokens,
        reportedCostUsd = costUsd?.let { UsdMicros(UsdMicroAmount.parse(it).micros) },
        occurredAt = occurredAt?.toInstant(),
    )

internal fun RevenueEventItemRequest.toDomain(): RevenueEventInput =
    RevenueEventInput(
        sourceEventId = sourceEventId,
        requestId = requestId,
        customerId = customerId,
        planCode = planCode,
        feature = feature,
        credits = LedgerAmount(CreditAmount.parse(credits).micros),
        estRevenueMinor = estRevenueMinor,
        occurredAt = occurredAt.toInstant(),
    )

internal fun MarginRow.toResponse(): MarginRowResponse =
    MarginRowResponse(
        groupKey = groupKey,
        requests = requests,
        llmCalls = llmCalls,
        credits = CreditAmount(ratedCredits.micros).toDecimalString(),
        estRevenueMinor = estRevenueMinor,
        costUsd = UsdMicroAmount(costUsd.micros).toDecimalString(),
        unpricedCalls = unpricedCalls,
        costMinor = costMinor?.toPlainString(),
        marginMinor = marginMinor?.stripTrailingZeros()?.toPlainString(),
        unconvertedCalls = unconvertedCalls,
    )

internal fun DisplayExchangeRate.toResponse(): DisplayExchangeRateResponse =
    DisplayExchangeRateResponse(
        minorPerUsd = minorPerUsd.stripTrailingZeros().toPlainString(),
        effectiveFrom = effectiveFrom.atOffset(ZoneOffset.UTC),
    )

private val DECIMAL_RATE = Regex("^\\d{1,14}(\\.\\d{1,6})?$")

internal fun DisplayExchangeRateUpsertRequest.toDomain(): DisplayExchangeRate {
    val rate =
        minorPerUsd.takeIf(DECIMAL_RATE::matches)?.let(::BigDecimal)?.takeIf { it > BigDecimal.ZERO }
            ?: throw InvalidAmountException(
                "Invalid display exchange rate '$minorPerUsd'. Expected a positive decimal with up to 6 fractional digits.",
            )
    return DisplayExchangeRate(effectiveFrom = effectiveFrom.toInstant(), minorPerUsd = rate)
}
