package com.hantolly.api.service

import com.hantolly.ledger.LedgerAmount
import com.hantolly.metering.LlmUsageEventInput
import com.hantolly.metering.MarginRow
import com.hantolly.metering.RatedNode
import com.hantolly.metering.RevenueEventInput
import com.hantolly.metering.UsageNodeInput
import com.hantolly.model.CreditAmount
import com.hantolly.model.LlmUsageItemRequest
import com.hantolly.model.MarginRowResponse
import com.hantolly.model.RatedNodeResponse
import com.hantolly.model.RevenueEventItemRequest
import com.hantolly.model.UsageNodeDto
import com.hantolly.model.UsdMicroAmount
import java.time.ZoneOffset

internal fun UsageNodeDto.toDomain(): UsageNodeInput =
    UsageNodeInput(
        node = node,
        model = model,
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        cacheReadTokens = cacheReadTokens,
        cacheWriteTokens = cacheWriteTokens,
        reportedCostUsdMicro = costUsd?.let { UsdMicroAmount.parse(it).micros },
    )

internal fun RatedNode.toResponse(): RatedNodeResponse =
    RatedNodeResponse(
        node = node,
        model = model,
        credits = CreditAmount(ratedCredits.micros).toDecimalString(),
        costUsd = UsdMicroAmount(costUsdMicro).toDecimalString(),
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
        reportedCostUsdMicro = costUsd?.let { UsdMicroAmount.parse(it).micros },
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
        costUsd = UsdMicroAmount(costUsdMicro).toDecimalString(),
        unpricedCalls = unpricedCalls,
    )
