package com.hantolly.api.error

import com.hantolly.api.auth.ForbiddenScopeException
import com.hantolly.api.auth.MissingIdempotencyKeyException
import com.hantolly.api.auth.UnauthorizedException
import com.hantolly.ledger.InsufficientBalanceException
import com.hantolly.metering.IdempotencyConflictException
import com.hantolly.metering.InvalidMarginQueryException
import com.hantolly.metering.InvalidPricingRuleException
import com.hantolly.metering.ModelRateNotFoundException
import com.hantolly.metering.PriceNotFoundException
import com.hantolly.model.ErrorCode
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.ServletWebRequest
import org.springframework.web.context.request.WebRequest
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.net.URI

@RestControllerAdvice
class ApiExceptionHandler : ResponseEntityExceptionHandler() {
    @ExceptionHandler(UnauthorizedException::class)
    fun handleUnauthorized(
        ex: UnauthorizedException,
        request: HttpServletRequest,
    ): ProblemDetail = ProblemDetails.of(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, ex.message ?: "Unauthorized", request)

    @ExceptionHandler(ForbiddenScopeException::class)
    fun handleForbiddenScope(
        ex: ForbiddenScopeException,
        request: HttpServletRequest,
    ): ProblemDetail =
        ProblemDetails.of(
            HttpStatus.FORBIDDEN,
            ErrorCode.FORBIDDEN_SCOPE,
            ex.message ?: "Forbidden scope",
            request,
            mapOf("required_scope" to ex.requiredScope.name, "actual_scope" to ex.actualScope.name),
        )

    @ExceptionHandler(MissingIdempotencyKeyException::class)
    fun handleMissingIdempotencyKey(
        ex: MissingIdempotencyKeyException,
        request: HttpServletRequest,
    ): ProblemDetail =
        ProblemDetails.of(HttpStatus.BAD_REQUEST, ErrorCode.MISSING_IDEMPOTENCY_KEY, ex.message ?: "Missing Idempotency-Key", request)

    @ExceptionHandler(PriceNotFoundException::class)
    fun handlePriceNotFound(
        ex: PriceNotFoundException,
        request: HttpServletRequest,
    ): ProblemDetail =
        ProblemDetails.of(HttpStatus.NOT_FOUND, ErrorCode.FEATURE_PRICE_NOT_FOUND, ex.message ?: "Feature price not found", request)

    @ExceptionHandler(ModelRateNotFoundException::class)
    fun handleModelRateNotFound(
        ex: ModelRateNotFoundException,
        request: HttpServletRequest,
    ): ProblemDetail =
        ProblemDetails.of(
            HttpStatus.NOT_FOUND,
            ErrorCode.MODEL_RATE_NOT_FOUND,
            ex.message ?: "Model token rate not found",
            request,
            mapOf("feature" to ex.feature, "model" to ex.model),
        )

    @ExceptionHandler(InvalidPricingRuleException::class)
    fun handleInvalidPricingRule(
        ex: InvalidPricingRuleException,
        request: HttpServletRequest,
    ): ProblemDetail =
        ProblemDetails.of(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PRICING_RULE, ex.message ?: "Invalid pricing rule", request)

    @ExceptionHandler(InvalidMarginQueryException::class)
    fun handleInvalidMarginQuery(
        ex: InvalidMarginQueryException,
        request: HttpServletRequest,
    ): ProblemDetail =
        ProblemDetails.of(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_MARGIN_QUERY, ex.message ?: "Invalid margin query", request)

    @ExceptionHandler(IdempotencyConflictException::class)
    fun handleIdempotencyConflict(
        ex: IdempotencyConflictException,
        request: HttpServletRequest,
    ): ProblemDetail = ProblemDetails.of(HttpStatus.CONFLICT, ErrorCode.IDEMPOTENCY_CONFLICT, ex.message ?: "Idempotency conflict", request)

    @ExceptionHandler(InsufficientBalanceException::class)
    fun handleInsufficientBalance(
        ex: InsufficientBalanceException,
        request: HttpServletRequest,
    ): ProblemDetail =
        ProblemDetails.of(HttpStatus.PAYMENT_REQUIRED, ErrorCode.INSUFFICIENT_BALANCE, ex.message ?: "Insufficient balance", request)

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(
        ex: IllegalArgumentException,
        request: HttpServletRequest,
    ): ProblemDetail {
        val msg = ex.message ?: "Validation failed"
        val code =
            if (msg.startsWith("Invalid credit") ||
                msg.startsWith("Invalid USD") ||
                msg.startsWith("Invalid per-token") ||
                msg.startsWith("Invalid display exchange rate")
            ) {
                ErrorCode.INVALID_AMOUNT
            } else {
                ErrorCode.VALIDATION_ERROR
            }
        return ProblemDetails.of(HttpStatus.BAD_REQUEST, code, msg, request)
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatch(
        ex: MethodArgumentTypeMismatchException,
        request: HttpServletRequest,
    ): ProblemDetail = ProblemDetails.of(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, ex.message ?: "Invalid parameter", request)

    @ExceptionHandler(Exception::class)
    fun handleUnexpected(
        ex: Exception,
        request: HttpServletRequest,
    ): ProblemDetail {
        log.error("Unhandled exception on {} {}", request.method, request.requestURI, ex)
        // Never echo internal exception messages to API clients.
        return ProblemDetails.of(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCode.INTERNAL_ERROR, "Internal server error", request)
    }

    /** Errors Spring MVC raises itself (unknown path, wrong method, unreadable body, ...) get a code matching their status. */
    override fun createResponseEntity(
        body: Any?,
        headers: HttpHeaders,
        statusCode: HttpStatusCode,
        request: WebRequest,
    ): ResponseEntity<Any> {
        if (body is ProblemDetail && body.properties?.containsKey("code") != true) {
            ProblemDetails.enrich(body, ErrorCode.forStatus(statusCode.value()), (request as? ServletWebRequest)?.request)
        }
        return super.createResponseEntity(body, headers, statusCode, request)
    }

    private companion object {
        private val log = LoggerFactory.getLogger(ApiExceptionHandler::class.java)
    }
}
