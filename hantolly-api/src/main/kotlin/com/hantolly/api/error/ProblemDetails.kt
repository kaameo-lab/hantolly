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
    ): ProblemDetail =
        ProblemDetail.forStatusAndDetail(status, detail).apply {
            type = URI.create(code.problemTypeUri())
            title = code.title
            request?.requestURI?.let { instance = URI.create(it) }
            setProperty("code", code.name)
            setProperty("details", details)
            request?.getHeader("X-Request-Id")?.takeIf { it.isNotBlank() }?.let {
                setProperty("requestId", it)
            }
        }
}
