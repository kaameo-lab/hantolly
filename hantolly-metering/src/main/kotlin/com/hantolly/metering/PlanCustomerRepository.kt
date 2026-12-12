package com.hantolly.metering

import com.hantolly.ledger.LedgerAmount
import org.springframework.jdbc.core.SqlParameterValue
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.ResultSet
import java.sql.Types
import java.util.UUID

class PlanCustomerRepository(
    private val jdbc: JdbcClient,
) {
    fun upsertPlan(
        tenantId: UUID,
        plan: PlanConfig,
    ): PlanConfig {
        jdbc
            .sql(
                """
                INSERT INTO plan (
                  tenant_id, code, unit_amount_minor, unit_credits, minor_per_credit,
                  expiry_policy, expiry_days, shortfall_policy, arrears_limit,
                  settlement_method, overage_minor_per_credit, updated_at
                )
                VALUES (
                  :tenantId, :code, :unitAmountMinor, :unitCredits, :minorPerCredit,
                  :expiryPolicy, :expiryDays, :shortfallPolicy, :arrearsLimit,
                  :settlementMethod, :overageMinorPerCredit, now()
                )
                ON CONFLICT (tenant_id, code)
                DO UPDATE SET
                  unit_amount_minor = EXCLUDED.unit_amount_minor,
                  unit_credits = EXCLUDED.unit_credits,
                  minor_per_credit = EXCLUDED.minor_per_credit,
                  expiry_policy = EXCLUDED.expiry_policy,
                  expiry_days = EXCLUDED.expiry_days,
                  shortfall_policy = EXCLUDED.shortfall_policy,
                  arrears_limit = EXCLUDED.arrears_limit,
                  settlement_method = EXCLUDED.settlement_method,
                  overage_minor_per_credit = EXCLUDED.overage_minor_per_credit,
                  updated_at = now()
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("code", plan.code)
            .param("unitAmountMinor", plan.unitAmountMinor)
            .param("unitCredits", plan.unitCredits.micros)
            .param("minorPerCredit", SqlParameterValue(Types.NUMERIC, plan.minorPerCredit))
            .param("expiryPolicy", plan.expiryPolicy)
            .param("expiryDays", SqlParameterValue(Types.INTEGER, plan.expiryDays))
            .param("shortfallPolicy", plan.shortfallPolicy)
            .param("arrearsLimit", plan.arrearsLimit.micros)
            .param("settlementMethod", plan.settlementMethod)
            .param("overageMinorPerCredit", SqlParameterValue(Types.NUMERIC, plan.overageMinorPerCredit))
            .update()

        return plan
    }

    fun upsertCustomer(
        tenantId: UUID,
        customer: CustomerConfig,
    ): CustomerConfig {
        jdbc
            .sql(
                """
                INSERT INTO customer (
                  tenant_id, customer_id, plan_code, shortfall_policy, arrears_limit, settlement_method, updated_at
                )
                VALUES (
                  :tenantId, :customerId, :planCode, :shortfallPolicy, :arrearsLimit, :settlementMethod, now()
                )
                ON CONFLICT (tenant_id, customer_id)
                DO UPDATE SET
                  plan_code = EXCLUDED.plan_code,
                  shortfall_policy = EXCLUDED.shortfall_policy,
                  arrears_limit = EXCLUDED.arrears_limit,
                  settlement_method = EXCLUDED.settlement_method,
                  updated_at = now()
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customer.customerId)
            .param("planCode", SqlParameterValue(Types.VARCHAR, customer.planCode))
            .param("shortfallPolicy", SqlParameterValue(Types.VARCHAR, customer.shortfallPolicy))
            .param("arrearsLimit", SqlParameterValue(Types.BIGINT, customer.arrearsLimit?.micros))
            .param("settlementMethod", SqlParameterValue(Types.VARCHAR, customer.settlementMethod))
            .update()

        return customer
    }

    fun findPlanForCustomer(
        tenantId: UUID,
        customerId: String,
    ): PlanConfig? =
        jdbc
            .sql(
                """
                SELECT p.code, p.unit_amount_minor, p.unit_credits, p.minor_per_credit,
                       p.expiry_policy, p.expiry_days, p.shortfall_policy, p.arrears_limit,
                       p.settlement_method, p.overage_minor_per_credit
                  FROM customer c
                  JOIN plan p
                    ON p.tenant_id = c.tenant_id AND p.code = c.plan_code
                 WHERE c.tenant_id = :tenantId AND c.customer_id = :customerId
                """.trimIndent(),
            ).param("tenantId", tenantId)
            .param("customerId", customerId)
            .query { rs, _ -> mapPlan(rs) }
            .optional()
            .orElse(null)

    private fun mapPlan(rs: ResultSet): PlanConfig =
        PlanConfig(
            code = rs.getString("code"),
            unitAmountMinor = rs.getLong("unit_amount_minor"),
            unitCredits = LedgerAmount(rs.getLong("unit_credits")),
            minorPerCredit = rs.getBigDecimal("minor_per_credit"),
            expiryPolicy = rs.getString("expiry_policy"),
            expiryDays = (rs.getObject("expiry_days") as? Number)?.toInt(),
            shortfallPolicy = rs.getString("shortfall_policy"),
            arrearsLimit = LedgerAmount(rs.getLong("arrears_limit")),
            settlementMethod = rs.getString("settlement_method"),
            overageMinorPerCredit = rs.getBigDecimal("overage_minor_per_credit"),
        )
}
