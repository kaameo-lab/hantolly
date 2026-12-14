package com.hantolly.metering

/**
 * Non-negative LLM provider cost in micro-dollars (1/1,000,000 USD).
 *
 * A distinct type from credit quantities so USD cost and credits cannot be mixed up at compile time.
 * Model price rates use it as "USD per 1,000,000 tokens".
 */
@JvmInline
value class UsdMicros(
    val micros: Long,
) : Comparable<UsdMicros> {
    init {
        require(micros >= 0) { "Invalid USD micro amount $micros: must be non-negative" }
    }

    operator fun plus(other: UsdMicros): UsdMicros = UsdMicros(Math.addExact(micros, other.micros))

    override fun compareTo(other: UsdMicros): Int = micros.compareTo(other.micros)

    companion object {
        val ZERO: UsdMicros = UsdMicros(0L)
    }
}
