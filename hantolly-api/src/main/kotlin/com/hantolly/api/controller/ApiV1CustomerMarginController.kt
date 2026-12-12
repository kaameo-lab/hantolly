package com.hantolly.api.controller

import com.hantolly.api.auth.ApiKeyScope
import com.hantolly.api.auth.requirePrincipal
import com.hantolly.api.service.MeteringApplicationService
import com.hantolly.model.CustomerResponse
import com.hantolly.model.CustomerUpsertRequest
import com.hantolly.model.MarginQueryResponse
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.RestController
import java.time.OffsetDateTime

@RestController
class ApiV1CustomerMarginController(
    private val meteringApplicationService: MeteringApplicationService,
) : ApiV1CustomerMarginApi {
    override fun upsertCustomer(
        request: HttpServletRequest,
        id: String,
        body: CustomerUpsertRequest,
    ): CustomerResponse {
        val principal = request.requirePrincipal(ApiKeyScope.SERVER)
        return meteringApplicationService.upsertCustomer(principal.tenantId, id, body)
    }

    override fun queryMargin(
        request: HttpServletRequest,
        from: OffsetDateTime,
        to: OffsetDateTime,
        group: String,
        feature: String?,
        customerId: String?,
        memberId: String?,
    ): MarginQueryResponse {
        val principal = request.requirePrincipal(ApiKeyScope.SERVER)
        return meteringApplicationService.queryMargin(
            tenantId = principal.tenantId,
            from = from,
            to = to,
            group = group,
            feature = feature,
            customerId = customerId,
            memberId = memberId,
        )
    }
}
