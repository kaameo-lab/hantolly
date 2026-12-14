package com.hantolly.proof

import org.jooq.DSLContext
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy
import javax.sql.DataSource

/**
 * A jOOQ context that joins the Spring transaction on the current thread, like the one Spring Boot configures
 * in hantolly-api, so jOOQ and JdbcClient repositories share one connection inside a TransactionTemplate.
 */
fun transactionAwareDsl(dataSource: DataSource): DSLContext = DSL.using(TransactionAwareDataSourceProxy(dataSource), SQLDialect.POSTGRES)
