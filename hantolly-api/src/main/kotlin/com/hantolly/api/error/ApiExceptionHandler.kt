package com.hantolly.api.error

import com.hantolly.api.auth.ForbiddenScopeException
import com.hantolly.api.auth.MissingIdempotencyKeyException
import com.hantolly.api.auth.UnauthorizedException
import com.hantolly.ledger.IdempotencyConflictException
import com.hantolly.ledger.InsufficientBalanceException
import com.hantolly.ledger.PriceNotFoundException
import com.hantolly.metering.InvalidMarginQueryException
import com.hantolly.metering.InvalidPricingRuleException
import com.hantolly.metering.ModelRateNotFoundException
import com.hantolly.model.ErrorCode
import com.hantolly.model.ErrorResponse
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

@RestControllerAdvice
class ApiExceptionHandler {
    @ExceptionHandler(UnauthorizedException::class)
    fun handleUnauthorized(ex: UnauthorizedException): ResponseEntity<ErrorResponse> =
        respond(HttpStatus.UNAUTHORIZED, ErrorCode.UNAUTHORIZED, ex.message ?: "Unauthorized")

    @ExceptionHandler(ForbiddenScopeException::class)
    fun handleForbiddenScope(ex: ForbiddenScopeException): ResponseEntity<ErrorResponse> =
        respond(
            HttpStatus.FORBIDDEN,
            ErrorCode.FORBIDDEN_SCOPE,
            ex.message ?: "Forbidden scope",
            mapOf("required_scope" to ex.requiredScope.name, "actual_scope" to ex.actualScope.name),
        )

    @ExceptionHandler(MissingIdempotencyKeyException::class)
    fun handleMissingIdempotencyKey(ex: MissingIdempotencyKeyException): ResponseEntity<ErrorResponse> =
        respond(HttpStatus.BAD_REQUEST, ErrorCode.MISSING_IDEMPOTENCY_KEY, ex.message ?: "Missing Idempotency-Key")

    @ExceptionHandler(PriceNotFoundException::class)
    fun handlePriceNotFound(ex: PriceNotFoundException): ResponseEntity<ErrorResponse> =
        respond(HttpStatus.NOT_FOUND, ErrorCode.FEATURE_PRICE_NOT_FOUND, ex.message ?: "Feature price not found")

    @ExceptionHandler(ModelRateNotFoundException::class)
    fun handleModelRateNotFound(ex: ModelRateNotFoundException): ResponseEntity<ErrorResponse> =
        respond(
            HttpStatus.NOT_FOUND,
            ErrorCode.MODEL_RATE_NOT_FOUND,
            ex.message ?: "Model token rate not found",
            mapOf("feature" to ex.feature, "model" to ex.model),
        )

    @ExceptionHandler(InvalidPricingRuleException::class)
    fun handleInvalidPricingRule(ex: InvalidPricingRuleException): ResponseEntity<ErrorResponse> =
        respond(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_PRICING_RULE, ex.message ?: "Invalid pricing rule")

    @ExceptionHandler(InvalidMarginQueryException::class)
    fun handleInvalidMarginQuery(ex: InvalidMarginQueryException): ResponseEntity<ErrorResponse> =
        respond(HttpStatus.BAD_REQUEST, ErrorCode.INVALID_MARGIN_QUERY, ex.message ?: "Invalid margin query")

    @ExceptionHandler(IdempotencyConflictException::class)
    fun handleIdempotencyConflict(ex: IdempotencyConflictException): ResponseEntity<ErrorResponse> =
        respond(HttpStatus.CONFLICT, ErrorCode.IDEMPOTENCY_CONFLICT, ex.message ?: "Idempotency conflict")

    @ExceptionHandler(InsufficientBalanceException::class)
    fun handleInsufficientBalance(ex: InsufficientBalanceException): ResponseEntity<ErrorResponse> =
        respond(HttpStatus.PAYMENT_REQUIRED, ErrorCode.INSUFFICIENT_BALANCE, ex.message ?: "Insufficient balance")

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgument(ex: IllegalArgumentException): ResponseEntity<ErrorResponse> {
        val msg = ex.message ?: "Validation failed"
        val code =
            if (msg.startsWith("Invalid credit") || msg.startsWith("Invalid USD") || msg.startsWith("Invalid per-token")) {
                ErrorCode.INVALID_AMOUNT
            } else {
                ErrorCode.VALIDATION_ERROR
            }
        return respond(HttpStatus.BAD_REQUEST, code, msg)
    }

    @ExceptionHandler(
        HttpMessageNotReadableException::class,
        MissingServletRequestParameterException::class,
        MethodArgumentTypeMismatchException::class,
    )
    fun handleBadRequest(ex: Exception): ResponseEntity<ErrorResponse> =
        respond(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, ex.message ?: "Malformed request")

    private fun respond(
        status: HttpStatus,
        code: ErrorCode,
        message: String,
        details: Map<String, Any?> = emptyMap(),
    ): ResponseEntity<ErrorResponse> =
        ResponseEntity
            .status(status)
            .body(ErrorResponse(code = code, message = message, details = details))
}
