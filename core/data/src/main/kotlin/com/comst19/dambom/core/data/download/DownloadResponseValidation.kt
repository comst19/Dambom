package com.comst19.dambom.core.data.download

import com.comst19.dambom.core.common.net.hasVideoFileExtension
import com.comst19.dambom.core.data.media.MP4_SIGNATURE_BYTES
import com.comst19.dambom.core.data.media.hasMp4FileTypeBox
import com.comst19.dambom.core.domain.model.DownloadFailureReason
import okhttp3.Response

internal fun validateDownloadResponse(
    url: String,
    response: Response,
    readPartialPrefix: () -> ByteArray,
): DownloadFailureReason? {
    val statusFailure = response.statusFailureReason()
    if (statusFailure != null) return statusFailure
    val contentType = response.body.contentType()?.toString()
    val unsupportedFormat =
        contentType.isTextOrJsonContentType() ||
            (!hasVideoHint(url, contentType) && !hasMp4Signature(response, readPartialPrefix)) ||
            (response.code != HTTP_PARTIAL_CONTENT && response.hasErrorDocumentPrefix())
    return if (unsupportedFormat) DownloadFailureReason.UNSUPPORTED_FORMAT else null
}

private fun Response.statusFailureReason(): DownloadFailureReason? =
    when {
        code == HTTP_UNAUTHORIZED || code == HTTP_FORBIDDEN -> DownloadFailureReason.ACCESS_RESTRICTED
        code == HTTP_RANGE_NOT_SATISFIABLE || !isSuccessful -> DownloadFailureReason.SERVER
        else -> null
    }

private fun String?.isTextOrJsonContentType(): Boolean = this != null && (startsWith("text/") || contains("json"))

private fun hasVideoHint(
    url: String,
    contentType: String?,
): Boolean = contentType?.startsWith("video/") == true || url.hasVideoFileExtension()

private fun hasMp4Signature(
    response: Response,
    readPartialPrefix: () -> ByteArray,
): Boolean =
    if (response.contentRangeStart()?.let { it > 0L } == true) {
        readPartialPrefix().hasMp4FileTypeBox()
    } else {
        response.peekBody(MP4_SIGNATURE_BYTES).bytes().hasMp4FileTypeBox()
    }

private fun Response.hasErrorDocumentPrefix(): Boolean {
    val prefix =
        peekBody(ERROR_DOCUMENT_PREFIX_BYTES)
            .string()
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            .lowercase()
    val isTextPrefix = prefix.none { it < ' ' && it !in "\t\r\n" }
    return isTextPrefix && ERROR_DOCUMENT_PREFIXES.any(prefix::startsWith)
}

private val ERROR_DOCUMENT_PREFIXES = listOf("<!doctype html", "<html", "{", "[")
private const val ERROR_DOCUMENT_PREFIX_BYTES = 512L
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
