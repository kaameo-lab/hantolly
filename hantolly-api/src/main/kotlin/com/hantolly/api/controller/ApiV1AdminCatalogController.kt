package com.hantolly.api.controller

import com.hantolly.api.auth.ApiKeyScope
import com.hantolly.api.auth.requirePrincipal
import com.hantolly.api.service.AdminCatalogApplicationService
import com.hantolly.model.DisplayExchangeRateResponse
import com.hantolly.model.DisplayExchangeRateUpsertRequest
import com.hantolly.model.ModelPriceResponse
import com.hantolly.model.ModelPriceUpsertRequest
import com.hantolly.model.PlanResponse
import com.hantolly.model.PlanUpsertRequest
import com.hantolly.model.PricingRuleResponse
import com.hantolly.model.PricingRuleUpsertRequest
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.RestController

@RestController
class ApiV1AdminCatalogController(
    private val adminCatalogService: AdminCatalogApplicationService,
) : ApiV1AdminCatalogApi {
    override fun upsertPlan(
        request: HttpServletRequest,
        code: String,
        body: PlanUpsertRequest,
    ): PlanResponse {
        val principal = request.requirePrincipal(ApiKeyScope.ADMIN)
        return adminCatalogService.upsertPlan(principal.tenantId, code, body)
    }

    override fun upsertPricingRule(
        request: HttpServletRequest,
        feature: String,
        body: PricingRuleUpsertRequest,
    ): PricingRuleResponse {
        val principal = request.requirePrincipal(ApiKeyScope.ADMIN)
        return adminCatalogService.upsertPricingRule(principal.tenantId, feature, body)
    }

    override fun upsertModelPrice(
        request: HttpServletRequest,
        model: String,
        body: ModelPriceUpsertRequest,
    ): ModelPriceResponse {
        val principal = request.requirePrincipal(ApiKeyScope.ADMIN)
        return adminCatalogService.upsertModelPrice(principal.tenantId, model, body)
    }

    override fun upsertDisplayExchangeRate(
        request: HttpServletRequest,
        body: DisplayExchangeRateUpsertRequest,
    ): DisplayExchangeRateResponse {
        val principal = request.requirePrincipal(ApiKeyScope.ADMIN)
        return adminCatalogService.upsertDisplayExchangeRate(principal.tenantId, body)
    }
}
