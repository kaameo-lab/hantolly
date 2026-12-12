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
        jdbc: JdbcClient,
        transactionManager: PlatformTransactionManager,
    ): IdempotencyGuard = IdempotencyGuard(jdbc, transactionManager)

    @Bean
    fun pricingRuleRepository(jdbc: JdbcClient): PricingRuleRepository = PricingRuleRepository(jdbc)

    @Bean
    fun modelPriceBookRepository(jdbc: JdbcClient): ModelPriceBookRepository = ModelPriceBookRepository(jdbc)

    @Bean
    fun planCustomerRepository(jdbc: JdbcClient): PlanCustomerRepository = PlanCustomerRepository(jdbc)

    @Bean
    fun marginQueryRepository(jdbc: JdbcClient): MarginQueryRepository = MarginQueryRepository(jdbc)

    @Bean
    fun meteringService(
        jdbc: JdbcClient,
        transactionManager: PlatformTransactionManager,
        pricingRules: PricingRuleRepository,
        modelPrices: ModelPriceBookRepository,
        planCustomers: PlanCustomerRepository,
        marginQueries: MarginQueryRepository,
        idempotencyGuard: IdempotencyGuard,
    ): MeteringService =
        MeteringService(
            jdbc = jdbc,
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
