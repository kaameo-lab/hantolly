package com.hantolly.api.error

import com.hantolly.model.ErrorCode
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import java.net.URI

internal object ProblemDetails {
    fun of(
        status: HttpStatus,
        code: ErrorCode,
        detail: String,
        request: HttpServletRequest? = null,
        details: Map<String, Any?> = emptyMap(),
    ): ProblemDetail = enrich(ProblemDetail.forStatusAndDetail(status, detail), code, request, details)

    /** Adds Hantolly's type, title, and extension members (code, details, requestId) to a problem detail. */
    fun enrich(
        problem: ProblemDetail,
        code: ErrorCode,
        request: HttpServletRequest?,
        details: Map<String, Any?> = emptyMap(),
    ): ProblemDetail =
        problem.apply {
            type = URI.create(code.problemTypeUri())
            title = code.title
            if (instance == null) request?.requestURI?.let { instance = URI.create(it) }
            setProperty("code", code.name)
            setProperty("details", details)
            request?.getHeader("X-Request-Id")?.takeIf { it.isNotBlank() }?.let {
                setProperty("requestId", it)
            }
        }
}
