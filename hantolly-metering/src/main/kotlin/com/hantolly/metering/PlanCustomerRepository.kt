package com.hantolly.metering

import com.hantolly.core.LedgerAmount
import com.hantolly.schema.jooq.tables.records.PlanRecord
import com.hantolly.schema.jooq.tables.references.CUSTOMER
import com.hantolly.schema.jooq.tables.references.PLAN
import org.jooq.DSLContext
import org.jooq.impl.DSL
import java.util.UUID

class PlanCustomerRepository(
    private val dsl: DSLContext,
) {
    fun upsertPlan(
        tenantId: UUID,
        plan: PlanConfig,
    ): PlanConfig {
        val p = PLAN
        dsl
            .insertInto(p)
            .set(p.TENANT_ID, tenantId)
            .set(p.CODE, plan.code)
            .set(p.UNIT_AMOUNT_MINOR, plan.unitAmountMinor)
            .set(p.UNIT_CREDITS, plan.unitCredits.micros)
            .set(p.MINOR_PER_CREDIT, plan.minorPerCredit)
            .set(p.EXPIRY_POLICY, plan.expiryPolicy)
            .set(p.EXPIRY_DAYS, plan.expiryDays)
            .set(p.SHORTFALL_POLICY, plan.shortfallPolicy)
            .set(p.ARREARS_LIMIT, plan.arrearsLimit.micros)
            .set(p.SETTLEMENT_METHOD, plan.settlementMethod)
            .set(p.OVERAGE_MINOR_PER_CREDIT, plan.overageMinorPerCredit)
            .set(p.UPDATED_AT, DSL.currentOffsetDateTime())
            .onConflict(p.TENANT_ID, p.CODE)
            .doUpdate()
            .set(p.UNIT_AMOUNT_MINOR, DSL.excluded(p.UNIT_AMOUNT_MINOR))
            .set(p.UNIT_CREDITS, DSL.excluded(p.UNIT_CREDITS))
            .set(p.MINOR_PER_CREDIT, DSL.excluded(p.MINOR_PER_CREDIT))
            .set(p.EXPIRY_POLICY, DSL.excluded(p.EXPIRY_POLICY))
            .set(p.EXPIRY_DAYS, DSL.excluded(p.EXPIRY_DAYS))
            .set(p.SHORTFALL_POLICY, DSL.excluded(p.SHORTFALL_POLICY))
            .set(p.ARREARS_LIMIT, DSL.excluded(p.ARREARS_LIMIT))
            .set(p.SETTLEMENT_METHOD, DSL.excluded(p.SETTLEMENT_METHOD))
            .set(p.OVERAGE_MINOR_PER_CREDIT, DSL.excluded(p.OVERAGE_MINOR_PER_CREDIT))
            .set(p.UPDATED_AT, DSL.currentOffsetDateTime())
            .execute()

        return plan
    }

    fun upsertCustomer(
        tenantId: UUID,
        customer: CustomerConfig,
    ): CustomerConfig {
        val c = CUSTOMER
        dsl
            .insertInto(c)
            .set(c.TENANT_ID, tenantId)
            .set(c.CUSTOMER_ID, customer.customerId)
            .set(c.PLAN_CODE, customer.planCode)
            .set(c.SHORTFALL_POLICY, customer.shortfallPolicy)
            .set(c.ARREARS_LIMIT, customer.arrearsLimit?.micros)
            .set(c.SETTLEMENT_METHOD, customer.settlementMethod)
            .set(c.UPDATED_AT, DSL.currentOffsetDateTime())
            .onConflict(c.TENANT_ID, c.CUSTOMER_ID)
            .doUpdate()
            .set(c.PLAN_CODE, DSL.excluded(c.PLAN_CODE))
            .set(c.SHORTFALL_POLICY, DSL.excluded(c.SHORTFALL_POLICY))
            .set(c.ARREARS_LIMIT, DSL.excluded(c.ARREARS_LIMIT))
            .set(c.SETTLEMENT_METHOD, DSL.excluded(c.SETTLEMENT_METHOD))
            .set(c.UPDATED_AT, DSL.currentOffsetDateTime())
            .execute()

        return customer
    }

    fun findPlanForCustomer(
        tenantId: UUID,
        customerId: String,
    ): PlanConfig? =
        dsl
            .select(*PLAN.fields())
            .from(CUSTOMER)
            .join(PLAN)
            .on(PLAN.TENANT_ID.eq(CUSTOMER.TENANT_ID), PLAN.CODE.eq(CUSTOMER.PLAN_CODE))
            .where(CUSTOMER.TENANT_ID.eq(tenantId), CUSTOMER.CUSTOMER_ID.eq(customerId))
            .fetchOneInto(PLAN)
            ?.toDomain()

    private fun PlanRecord.toDomain(): PlanConfig =
        PlanConfig(
            code = code,
            unitAmountMinor = unitAmountMinor,
            unitCredits = LedgerAmount(unitCredits),
            minorPerCredit = minorPerCredit,
            expiryPolicy = requireNotNull(expiryPolicy),
            expiryDays = expiryDays,
            shortfallPolicy = requireNotNull(shortfallPolicy),
            arrearsLimit = LedgerAmount(requireNotNull(arrearsLimit)),
            settlementMethod = requireNotNull(settlementMethod),
            overageMinorPerCredit = overageMinorPerCredit,
        )
}
