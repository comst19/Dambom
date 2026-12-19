package com.comst19.dambom.core.data.download

import kotlinx.coroutines.delay
import java.io.IOException

internal class DownloadConstraints(
    val networkSession: DownloadNetworkSession?,
    private val isConstraintSatisfied: () -> Boolean,
    private val recheckDelayMillis: Long,
) {
    fun canStartTransfer(): Boolean {
        val hasNetwork = networkSession == null || networkSession.currentBinding() != null
        return hasNetwork && isConstraintSatisfied()
    }

    suspend fun wasLost(failure: IOException): Boolean {
        val missingNetwork =
            generateSequence<Throwable>(failure) { it.cause }
                .take(MAX_CAUSE_CHAIN_DEPTH)
                .any { it is MissingJobNetworkException }
        return when {
            missingNetwork || !canStartTransfer() -> {
                true
            }

            networkSession == null || recheckDelayMillis <= 0L -> {
                false
            }

            else -> {
                // Connectivity updates may arrive just after the socket failure.
                delay(recheckDelayMillis)
                !canStartTransfer()
            }
        }
    }
}

private const val MAX_CAUSE_CHAIN_DEPTH = 16
