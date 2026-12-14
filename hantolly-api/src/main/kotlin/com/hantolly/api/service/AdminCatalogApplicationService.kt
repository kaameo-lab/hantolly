package com.hantolly.api.service

import com.hantolly.core.LedgerAmount
import com.hantolly.metering.InvalidPricingRuleException
import com.hantolly.metering.MeteringService
import com.hantolly.metering.ModelPriceVersion
import com.hantolly.metering.PlanConfig
import com.hantolly.metering.PricingRuleType
import com.hantolly.metering.PricingRuleVersion
import com.hantolly.metering.TokenCreditRate
import com.hantolly.metering.UsdMicros
import com.hantolly.model.CreditAmount
import com.hantolly.model.DisplayExchangeRateResponse
import com.hantolly.model.DisplayExchangeRateUpsertRequest
import com.hantolly.model.ModelPriceResponse
import com.hantolly.model.ModelPriceUpsertRequest
import com.hantolly.model.ModelTokenRateDto
import com.hantolly.model.PlanResponse
import com.hantolly.model.PlanUpsertRequest
import com.hantolly.model.PricingRuleResponse
import com.hantolly.model.PricingRuleTypeDto
import com.hantolly.model.PricingRuleUpsertRequest
import com.hantolly.model.TokenRate
import com.hantolly.model.UsdMicroAmount
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.ZoneOffset
import java.util.UUID

@Service
class AdminCatalogApplicationService(
    private val metering: MeteringService,
) {
    fun upsertPlan(
        tenantId: UUID,
        code: String,
        body: PlanUpsertRequest,
    ): PlanResponse {
        val saved =
            metering.upsertPlan(
                tenantId = tenantId,
                plan =
                    PlanConfig(
                        code = code,
                        unitAmountMinor = body.unitAmountMinor,
                        unitCredits = LedgerAmount(CreditAmount.parse(body.unitCredits).micros),
                        minorPerCredit = body.minorPerCredit?.let { BigDecimal(it) },
                        expiryPolicy = body.expiryPolicy,
                        expiryDays = body.expiryDays,
                        shortfallPolicy = body.shortfallPolicy,
                        arrearsLimit = LedgerAmount(CreditAmount.parse(body.arrearsLimit).micros),
                        settlementMethod = body.settlementMethod,
                        overageMinorPerCredit = body.overageMinorPerCredit?.let { BigDecimal(it) },
                    ),
            )
        return PlanResponse(
            code = saved.code,
            unitAmountMinor = saved.unitAmountMinor,
            unitCredits = CreditAmount(saved.unitCredits.micros).toDecimalString(),
            minorPerCredit = saved.minorPerCredit?.stripTrailingZeros()?.toPlainString(),
            expiryPolicy = saved.expiryPolicy,
            expiryDays = saved.expiryDays,
            shortfallPolicy = saved.shortfallPolicy,
            arrearsLimit = CreditAmount(saved.arrearsLimit.micros).toDecimalString(),
            settlementMethod = saved.settlementMethod,
            overageMinorPerCredit = saved.overageMinorPerCredit?.stripTrailingZeros()?.toPlainString(),
        )
    }

    fun upsertPricingRule(
        tenantId: UUID,
        feature: String,
        body: PricingRuleUpsertRequest,
    ): PricingRuleResponse {
        val saved = metering.upsertPricingRule(tenantId, buildPricingRule(feature, body))
        val amountStr = CreditAmount(saved.creditsOrUnitPrice.micros).toDecimalString()
        return PricingRuleResponse(
            feature = saved.feature,
            rule = PricingRuleTypeDto.valueOf(saved.ruleType.name),
            credits = if (saved.ruleType == PricingRuleType.FIXED_PER_REQUEST) amountStr else null,
            creditsPerUnit = if (saved.ruleType == PricingRuleType.QUANTITY_X_UNIT) amountStr else null,
            rates =
                saved.tokenRates.mapValues { (_, rate) ->
                    ModelTokenRateDto(
                        input = TokenRate(rate.inputMicrosPer1m).toPerTokenDecimalString(),
                        output = TokenRate(rate.outputMicrosPer1m).toPerTokenDecimalString(),
                        cacheRead = TokenRate(rate.cacheReadMicrosPer1m).toPerTokenDecimalString(),
                        cacheWrite = TokenRate(rate.cacheWriteMicrosPer1m).toPerTokenDecimalString(),
                    )
                },
            effectiveFrom = saved.effectiveFrom.atOffset(ZoneOffset.UTC),
        )
    }

    fun upsertModelPrice(
        tenantId: UUID,
        model: String,
        body: ModelPriceUpsertRequest,
    ): ModelPriceResponse {
        val saved =
            metering.upsertModelPrice(
                tenantId = tenantId,
                price =
                    ModelPriceVersion(
                        model = model,
                        inputUsdPer1m = UsdMicros(UsdMicroAmount.parse(body.inputUsdPer1m).micros),
                        outputUsdPer1m = UsdMicros(UsdMicroAmount.parse(body.outputUsdPer1m).micros),
                        cacheReadUsdPer1m = UsdMicros(UsdMicroAmount.parse(body.cacheReadUsdPer1m).micros),
                        cacheWriteUsdPer1m = UsdMicros(UsdMicroAmount.parse(body.cacheWriteUsdPer1m).micros),
                        effectiveFrom = body.effectiveFrom.toInstant(),
                    ),
            )
        return ModelPriceResponse(
            model = saved.model,
            inputUsdPer1m = UsdMicroAmount(saved.inputUsdPer1m.micros).toDecimalString(),
            outputUsdPer1m = UsdMicroAmount(saved.outputUsdPer1m.micros).toDecimalString(),
            cacheReadUsdPer1m = UsdMicroAmount(saved.cacheReadUsdPer1m.micros).toDecimalString(),
            cacheWriteUsdPer1m = UsdMicroAmount(saved.cacheWriteUsdPer1m.micros).toDecimalString(),
            effectiveFrom = saved.effectiveFrom.atOffset(ZoneOffset.UTC),
        )
    }

    fun upsertDisplayExchangeRate(
        tenantId: UUID,
        body: DisplayExchangeRateUpsertRequest,
    ): DisplayExchangeRateResponse = metering.upsertDisplayExchangeRate(tenantId, body.toDomain()).toResponse()

    private fun buildPricingRule(
        feature: String,
        body: PricingRuleUpsertRequest,
    ): PricingRuleVersion {
        val effectiveAt = body.effectiveFrom.toInstant()
        return when (body.rule) {
            PricingRuleTypeDto.FIXED_PER_REQUEST -> {
                val raw = body.credits ?: throw InvalidPricingRuleException("FIXED_PER_REQUEST requires 'credits'")
                PricingRuleVersion(
                    feature = feature,
                    ruleType = PricingRuleType.FIXED_PER_REQUEST,
                    creditsOrUnitPrice = LedgerAmount(CreditAmount.parse(raw).micros),
                    effectiveFrom = effectiveAt,
                )
            }

            PricingRuleTypeDto.QUANTITY_X_UNIT -> {
                val raw = body.creditsPerUnit ?: throw InvalidPricingRuleException("QUANTITY_X_UNIT requires 'creditsPerUnit'")
                PricingRuleVersion(
                    feature = feature,
                    ruleType = PricingRuleType.QUANTITY_X_UNIT,
                    creditsOrUnitPrice = LedgerAmount(CreditAmount.parse(raw).micros),
                    effectiveFrom = effectiveAt,
                )
            }

            PricingRuleTypeDto.MODEL_TOKEN_RATES -> {
                val parsedRates =
                    body.rates.mapValues { (_, dto) ->
                        TokenCreditRate(
                            inputMicrosPer1m = TokenRate.parsePerToken(dto.input).microsPer1mTokens,
                            outputMicrosPer1m = TokenRate.parsePerToken(dto.output).microsPer1mTokens,
                            cacheReadMicrosPer1m = TokenRate.parsePerToken(dto.cacheRead).microsPer1mTokens,
                            cacheWriteMicrosPer1m = TokenRate.parsePerToken(dto.cacheWrite).microsPer1mTokens,
                        )
                    }
                PricingRuleVersion(
                    feature = feature,
                    ruleType = PricingRuleType.MODEL_TOKEN_RATES,
                    creditsOrUnitPrice = LedgerAmount.ZERO,
                    tokenRates = parsedRates,
                    effectiveFrom = effectiveAt,
                )
            }
        }
    }
}
