package com.hantolly.metering

import com.hantolly.ledger.IdempotencyConflictException
import org.springframework.jdbc.core.simple.JdbcClient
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
    private val jdbc: JdbcClient,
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
            val claimed =
                jdbc
                    .sql(
                        """
                        INSERT INTO idempotency_record (tenant_id, key, endpoint, request_hash)
                        VALUES (:tenantId, :key, :endpoint, :hash)
                        ON CONFLICT (tenant_id, key) DO NOTHING
                        RETURNING key
                        """.trimIndent(),
                    ).param("tenantId", tenantId)
                    .param("key", key)
                    .param("endpoint", endpoint)
                    .param("hash", requestHash)
                    .query(String::class.java)
                    .optional()
                    .isPresent

            if (!claimed) {
                val existing =
                    jdbc
                        .sql(
                            """
                            SELECT endpoint, request_hash, http_status, response::text AS response_text
                              FROM idempotency_record
                             WHERE tenant_id = :tenantId AND key = :key
                            """.trimIndent(),
                        ).param("tenantId", tenantId)
                        .param("key", key)
                        .query { rs, _ ->
                            StoredRecord(
                                endpoint = rs.getString("endpoint"),
                                requestHash = rs.getBytes("request_hash"),
                                httpStatus = rs.getInt("http_status"),
                                responseText = rs.getString("response_text"),
                            )
                        }.single()

                if (existing.endpoint != endpoint || !existing.requestHash.contentEquals(requestHash)) {
                    throw IdempotencyConflictException(key)
                }
                return@execute IdempotencyExecution(
                    response = IdempotentResponse(existing.httpStatus, existing.responseText),
                    replayed = true,
                )
            }

            val result = action()
            val canonicalJson =
                jdbc
                    .sql(
                        """
                        UPDATE idempotency_record
                           SET http_status = :status, response = CAST(:response AS jsonb)
                         WHERE tenant_id = :tenantId AND key = :key
                         RETURNING response::text
                        """.trimIndent(),
                    ).param("status", result.httpStatus)
                    .param("response", result.bodyJson)
                    .param("tenantId", tenantId)
                    .param("key", key)
                    .query(String::class.java)
                    .single()

            IdempotencyExecution(
                response = IdempotentResponse(result.httpStatus, canonicalJson),
                replayed = false,
            )
        }

    private data class StoredRecord(
        val endpoint: String,
        val requestHash: ByteArray,
        val httpStatus: Int,
        val responseText: String,
    )
}
