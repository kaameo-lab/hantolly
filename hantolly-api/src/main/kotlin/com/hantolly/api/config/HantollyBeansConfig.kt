package com.hantolly.api.config

import com.hantolly.api.auth.TenantApiKeyRepository
import com.hantolly.ledger.LedgerEngine
import com.hantolly.ledger.LedgerMaintenanceService
import com.hantolly.metering.IdempotencyGuard
import com.hantolly.metering.MarginQueryRepository
import com.hantolly.metering.MeteringService
import com.hantolly.metering.ModelPriceBookRepository
import com.hantolly.metering.PlanCustomerRepository
import com.hantolly.metering.PricingRuleRepository
import org.jooq.DSLContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager

@Configuration
class HantollyBeansConfig {
    @Bean
    fun tenantApiKeyRepository(jdbc: JdbcClient): TenantApiKeyRepository = TenantApiKeyRepository(jdbc)

    @Bean
    fun idempotencyGuard(
        dsl: DSLContext,
        transactionManager: PlatformTransactionManager,
    ): IdempotencyGuard = IdempotencyGuard(dsl, transactionManager)

    @Bean
    fun pricingRuleRepository(dsl: DSLContext): PricingRuleRepository = PricingRuleRepository(dsl)

    @Bean
    fun modelPriceBookRepository(dsl: DSLContext): ModelPriceBookRepository = ModelPriceBookRepository(dsl)

    @Bean
    fun planCustomerRepository(dsl: DSLContext): PlanCustomerRepository = PlanCustomerRepository(dsl)

    @Bean
    fun marginQueryRepository(dsl: DSLContext): MarginQueryRepository = MarginQueryRepository(dsl)

    @Bean
    fun meteringService(
        dsl: DSLContext,
        transactionManager: PlatformTransactionManager,
        pricingRules: PricingRuleRepository,
        modelPrices: ModelPriceBookRepository,
        planCustomers: PlanCustomerRepository,
        marginQueries: MarginQueryRepository,
        idempotencyGuard: IdempotencyGuard,
    ): MeteringService =
        MeteringService(
            dsl = dsl,
            transactionManager = transactionManager,
            pricingRules = pricingRules,
            modelPrices = modelPrices,
            planCustomers = planCustomers,
            marginQueries = marginQueries,
            idempotencyGuard = idempotencyGuard,
        )

    @Bean
    fun ledgerEngine(
        jdbc: JdbcClient,
        transactionManager: PlatformTransactionManager,
    ): LedgerEngine = LedgerEngine(jdbc, transactionManager)

    @Bean
    fun ledgerMaintenanceService(
        jdbc: JdbcClient,
        ledgerEngine: LedgerEngine,
        transactionManager: PlatformTransactionManager,
    ): LedgerMaintenanceService = LedgerMaintenanceService(jdbc, ledgerEngine, transactionManager)
}
