package com.comst19.dambom.core.data.download

import okhttp3.Request
import okhttp3.Response

internal sealed interface DownloadResumeDecision {
    data object RestartWithoutPartial : DownloadResumeDecision

    data class RequestReady(
        val rangeStart: Long,
        val request: Request,
    ) : DownloadResumeDecision
}

internal sealed interface DownloadResponseDisposition {
    data object Restart : DownloadResponseDisposition

    data class Write(
        val append: Boolean,
        val initialBytes: Long,
        val totalBytes: Long?,
        val validator: String?,
    ) : DownloadResponseDisposition
}

internal fun strongDownloadValidator(raw: String?): String? = raw?.takeIf { it.isNotBlank() && !it.startsWith("W/") }

internal fun Response.downloadValidator(): String? =
    (header("ETag") ?: header("Last-Modified"))?.takeUnless {
        it.startsWith("W/")
    }

internal fun prepareDownloadRequest(
    url: String,
    partialBytes: Long,
    rawValidator: String?,
): DownloadResumeDecision {
    val rangeStart = partialBytes.coerceAtLeast(0L)
    val validator = strongDownloadValidator(rawValidator)
    if (rangeStart > 0L && validator == null) {
        return DownloadResumeDecision.RestartWithoutPartial
    }
    return DownloadResumeDecision.RequestReady(
        rangeStart = rangeStart,
        request = buildDownloadRequest(url, rangeStart, validator),
    )
}

internal fun buildDownloadRequest(
    url: String,
    rangeStart: Long,
    validator: String?,
): Request =
    Request
        .Builder()
        .url(url)
        .apply {
            if (rangeStart > 0L) {
                header("Range", "bytes=$rangeStart-")
                header("If-Range", checkNotNull(strongDownloadValidator(validator)))
            }
        }.build()

internal fun Response.contentRangeStart(): Long? =
    header("Content-Range")
        ?.substringAfter("bytes ", missingDelimiterValue = "")
        ?.substringBefore('-')
        ?.toLongOrNull()

internal fun Response.totalBytes(initialBytes: Long): Long? {
    val contentRangeTotal =
        header("Content-Range")
            ?.substringAfter('/')
            ?.takeIf { it != "*" }
            ?.toLongOrNull()
    if (contentRangeTotal != null) return contentRangeTotal
    return body.contentLength().takeIf { it >= 0L }?.plus(initialBytes)
}

internal fun Response.requiresRestart(rangeStart: Long): Boolean =
    rangeStart > 0L &&
        (code == HTTP_RANGE_NOT_SATISFIABLE || (code == HTTP_PARTIAL_CONTENT && contentRangeStart() != rangeStart))

internal fun Response.resolveDownloadDisposition(rangeStart: Long): DownloadResponseDisposition {
    if (requiresRestart(rangeStart)) return DownloadResponseDisposition.Restart
    val append = rangeStart > 0L && code == HTTP_PARTIAL_CONTENT
    val initialBytes = if (append) rangeStart else 0L
    return DownloadResponseDisposition.Write(
        append = append,
        initialBytes = initialBytes,
        totalBytes = totalBytes(initialBytes),
        validator = downloadValidator(),
    )
}

internal const val HTTP_PARTIAL_CONTENT = 206
internal const val HTTP_RANGE_NOT_SATISFIABLE = 416
