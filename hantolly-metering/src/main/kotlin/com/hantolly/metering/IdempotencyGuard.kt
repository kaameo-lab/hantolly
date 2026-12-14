package com.hantolly.metering

import com.hantolly.schema.jooq.tables.references.IDEMPOTENCY_RECORD
import org.jooq.DSLContext
import org.jooq.JSONB
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

data class IdempotentResponse(
    val httpStatus: Int,
    val bodyJson: String,
)

data class IdempotencyExecution(
    val response: IdempotentResponse,
    val replayed: Boolean,
)

/**
 * Enforces exact-once execution for state-changing operations under READ COMMITTED isolation.
 *
 * - First claimer runs [action] inside the same database transaction and persists the response.
 * - Concurrent duplicates block on the PK conflict until the first transaction finishes:
 *   - If the first commits, duplicates read the stored response and replay it.
 *   - If the first rolls back (e.g. 402 insufficient balance or 5xx), a duplicate claims the key.
 * - Mismatched endpoint or request hash throws [IdempotencyConflictException].
 */
class IdempotencyGuard(
    private val dsl: DSLContext,
    transactionManager: PlatformTransactionManager,
) {
    private val txTemplate =
        TransactionTemplate(transactionManager).apply {
            isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
            propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRED
        }

    fun execute(
        tenantId: UUID,
        key: String,
        endpoint: String,
        requestHash: ByteArray,
        action: () -> IdempotentResponse,
    ): IdempotencyExecution =
        txTemplate.execute {
            val r = IDEMPOTENCY_RECORD
            val claimed =
                dsl
                    .insertInto(r)
                    .set(r.TENANT_ID, tenantId)
                    .set(r.KEY, key)
                    .set(r.ENDPOINT, endpoint)
                    .set(r.REQUEST_HASH, requestHash)
                    .onConflict(r.TENANT_ID, r.KEY)
                    .doNothing()
                    .returning(r.KEY)
                    .fetchOne() != null

            if (!claimed) {
                val existing =
                    dsl
                        .selectFrom(r)
                        .where(r.TENANT_ID.eq(tenantId), r.KEY.eq(key))
                        .fetchSingle()

                if (existing.endpoint != endpoint || !existing.requestHash.contentEquals(requestHash)) {
                    throw IdempotencyConflictException(key)
                }
                return@execute IdempotencyExecution(
                    response = IdempotentResponse(requireNotNull(existing.httpStatus), requireNotNull(existing.response).data()),
                    replayed = true,
                )
            }

            val result = action()
            // Read back PostgreSQL's canonical jsonb text so first responses and replays are byte-identical
            val canonicalJson =
                dsl
                    .update(r)
                    .set(r.HTTP_STATUS, result.httpStatus)
                    .set(r.RESPONSE, JSONB.valueOf(result.bodyJson))
                    .where(r.TENANT_ID.eq(tenantId), r.KEY.eq(key))
                    .returning(r.RESPONSE)
                    .fetchSingle()
                    .get(r.RESPONSE)

            IdempotencyExecution(
                response = IdempotentResponse(result.httpStatus, requireNotNull(canonicalJson).data()),
                replayed = false,
            )
        }
}
