package com.comst19.dambom.core.data.download

import okhttp3.OkHttpClient
import java.io.InterruptedIOException

// Media3 fails the whole download on the first HTTP error from any segment.
internal fun OkHttpClient.withStreamRetry(baseDelayMillis: Long = 1_000L): OkHttpClient =
    newBuilder()
        .addInterceptor { chain ->
            var response = chain.proceed(chain.request())
            var retries = 0
            while (response.code in TEMPORARY_HTTP_CODES && retries < MAX_STREAM_RETRIES) {
                val retryAfterMillis = (response.header("Retry-After")?.toLongOrNull() ?: 0L) * MILLIS_PER_SECOND
                if (retryAfterMillis > MAX_RETRY_DELAY_MILLIS) break
                response.close()
                try {
                    Thread.sleep(maxOf(baseDelayMillis shl retries, retryAfterMillis))
                } catch (failure: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Stream retry canceled").apply { initCause(failure) }
                }
                retries++
                response = chain.proceed(chain.request())
            }
            response
        }.build()

@Suppress("MagicNumber")
private val TEMPORARY_HTTP_CODES = setOf(408, 429, 500, 502, 503, 504)
private const val MAX_STREAM_RETRIES = 3
private const val MILLIS_PER_SECOND = 1_000L
private const val MAX_RETRY_DELAY_MILLIS = 30_000L
