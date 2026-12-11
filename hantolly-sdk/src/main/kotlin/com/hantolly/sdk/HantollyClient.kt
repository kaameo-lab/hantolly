package com.hantolly.sdk

import java.time.Duration

enum class FailoverMode {
    ALLOW,
    BLOCK,
}

data class FeaturePolicy(
    val mode: FailoverMode = FailoverMode.ALLOW,
    val reserveTimeout: Duration = Duration.ofMillis(300),
    val offlineCapPerCustomer: Int = 10,
)

interface HantollyClient {
    fun <T> executeWithCredit(
        customerId: String,
        feature: String,
        quantity: Long = 1L,
        idempotencyKey: String,
        action: () -> T,
    ): T
}
