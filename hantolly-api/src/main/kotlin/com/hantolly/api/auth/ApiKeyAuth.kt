package com.hantolly.api.auth

import com.hantolly.api.error.ProblemDetails
import com.hantolly.core.UuidV7
import com.hantolly.metering.IdempotencyHasher
import com.hantolly.model.ErrorCode
import com.hantolly.schema.jooq.tables.references.TENANT_API_KEY
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.jooq.DSLContext
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.ObjectMapper
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

enum class ApiKeyScope {
    SERVER,
    ADMIN,
}

data class TenantPrincipal(
    val tenantId: UUID,
    val scope: ApiKeyScope,
    val keyPrefix: String,
)

class UnauthorizedException(
    message: String,
) : RuntimeException(message)

class ForbiddenScopeException(
    val requiredScope: ApiKeyScope,
    val actualScope: ApiKeyScope,
) : RuntimeException("Scope '$requiredScope' required, but key has scope '$actualScope'")

class MissingIdempotencyKeyException : RuntimeException("Header 'Idempotency-Key' is required for this endpoint")

class TenantApiKeyRepository(
    private val dsl: DSLContext,
) {
    private val secureRandom = SecureRandom()

    fun findActiveByRawKey(rawKey: String): TenantPrincipal? {
        val k = TENANT_API_KEY
        return dsl
            .select(k.TENANT_ID, k.SCOPE, k.KEY_PREFIX)
            .from(k)
            .where(k.KEY_HASH.eq(IdempotencyHasher.sha256(rawKey)), k.REVOKED_AT.isNull)
            .fetchOne {
                TenantPrincipal(
                    tenantId = requireNotNull(it.get(k.TENANT_ID)),
                    scope = ApiKeyScope.valueOf(requireNotNull(it.get(k.SCOPE))),
                    keyPrefix = requireNotNull(it.get(k.KEY_PREFIX)),
                )
            }
    }

    fun issueKey(
        tenantId: UUID,
        scope: ApiKeyScope,
        environment: String = "live",
    ): String {
        val randomBytes = ByteArray(24)
        secureRandom.nextBytes(randomBytes)
        val suffix = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes)
        val rawKey = "ht_${environment}_$suffix"

        val k = TENANT_API_KEY
        dsl
            .insertInto(k)
            .set(k.ID, UuidV7.generate())
            .set(k.TENANT_ID, tenantId)
            .set(k.KEY_PREFIX, rawKey.take(16))
            .set(k.KEY_HASH, IdempotencyHasher.sha256(rawKey))
            .set(k.SCOPE, scope.name)
            .execute()

        return rawKey
    }
}

@Component
class ApiKeyAuthFilter(
    private val apiKeyRepo: TenantApiKeyRepository,
    private val objectMapper: ObjectMapper,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean = !request.requestURI.startsWith("/api/v1/")

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val authHeader = request.getHeader("Authorization")
        if (authHeader.isNullOrBlank() || !authHeader.startsWith(BEARER_PREFIX)) {
            writeUnauthorized(request, response, "Missing or malformed Authorization Bearer token")
            return
        }

        val rawKey = authHeader.removePrefix(BEARER_PREFIX).trim()
        val principal = apiKeyRepo.findActiveByRawKey(rawKey)
        if (principal == null) {
            writeUnauthorized(request, response, "Invalid or revoked API key")
            return
        }

        request.setAttribute(ATTR_PRINCIPAL, principal)
        filterChain.doFilter(request, response)
    }

    private fun writeUnauthorized(
        request: HttpServletRequest,
        response: HttpServletResponse,
        message: String,
    ) {
        response.status = HttpServletResponse.SC_UNAUTHORIZED
        response.contentType = MediaType.APPLICATION_PROBLEM_JSON_VALUE
        response.writer.write(
            objectMapper.writeValueAsString(
                ProblemDetails.of(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, message, request),
            ),
        )
    }

    companion object {
        const val ATTR_PRINCIPAL: String = "hantolly.tenantPrincipal"
        private const val BEARER_PREFIX: String = "Bearer "
    }
}

internal fun HttpServletRequest.requirePrincipal(requiredScope: ApiKeyScope): TenantPrincipal {
    val principal =
        getAttribute(ApiKeyAuthFilter.ATTR_PRINCIPAL) as? TenantPrincipal
            ?: throw UnauthorizedException("Unauthenticated request")
    if (principal.scope != requiredScope) {
        throw ForbiddenScopeException(requiredScope = requiredScope, actualScope = principal.scope)
    }
    return principal
}

internal fun HttpServletRequest.requireIdempotencyKey(): String {
    val key = getHeader("Idempotency-Key")?.trim()
    if (key.isNullOrEmpty()) {
        throw MissingIdempotencyKeyException()
    }
    return key
}
