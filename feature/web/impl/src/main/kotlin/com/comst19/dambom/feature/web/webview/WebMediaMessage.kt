package com.comst19.dambom.feature.web.webview

import com.comst19.dambom.core.common.net.isHttpUrl
import com.comst19.dambom.core.domain.model.InlineHls
import com.comst19.dambom.core.domain.model.MAX_MEDIA_TITLE_LENGTH
import com.comst19.dambom.core.domain.model.MAX_MEDIA_URL_LENGTH
import com.comst19.dambom.core.domain.model.MediaResourceRequest
import org.json.JSONObject
import java.net.URI

internal fun parseWebMediaMessage(
    message: String?,
    currentPageUrl: String?,
    isMainFrame: Boolean,
): MediaResourceRequest? {
    if (message != null && message.startsWith(HLS_PREFIX)) {
        return parseInlinePlaylist(message, currentPageUrl, isMainFrame)
    }
    return parseMediaMetadata(message, currentPageUrl, isMainFrame)
}

private fun parseInlinePlaylist(
    message: String,
    currentPageUrl: String?,
    isMainFrame: Boolean,
): MediaResourceRequest? {
    val start = HLS_PREFIX.length
    val end = message.indexOf('\n', startIndex = start)
    if (end !in start..(MAX_MEDIA_URL_LENGTH + start) || message.length - end - 1 > InlineHls.MAX_BYTES) return null
    val page = message.substring(start, end).validatedMediaUrl()
    val belongsToPage = !isMainFrame || page?.substringBefore('#') == currentPageUrl?.substringBefore('#')
    return if (page != null && belongsToPage) {
        InlineHls.parse(message.substring(end + 1))?.let { MediaResourceRequest(it.url, inlineHls = it) }
    } else {
        null
    }
}

private fun parseMediaMetadata(
    message: String?,
    currentPageUrl: String?,
    isMainFrame: Boolean,
): MediaResourceRequest? {
    val parsed =
        message
            ?.takeIf { it.length <= MAX_MEDIA_MESSAGE_LENGTH }
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?: return null
    val belongsToPage =
        !isMainFrame || parsed.optString("pageUrl").substringBefore('#') == currentPageUrl?.substringBefore('#')
    val url = (parsed.opt("url") as? String)?.validatedMediaUrl()
    return if (belongsToPage && url != null) {
        val poster = (parsed.opt("poster") as? String)?.validatedMediaUrl()
        val title = (parsed.opt("title") as? String)?.trim()?.take(MAX_MEDIA_TITLE_LENGTH)?.takeIf(String::isNotBlank)
        MediaResourceRequest(url, thumbnailUrl = poster, title = title, isProtected = parsed.opt("protected") == true)
    } else {
        null
    }
}

private fun String.validatedMediaUrl(): String? =
    takeIf { value ->
        value.length <= MAX_MEDIA_URL_LENGTH && value.isHttpUrl() &&
            runCatching { URI(value).rawUserInfo == null }.getOrDefault(false)
    }

private const val HLS_PREFIX = "HLS\n"
private const val MAX_MEDIA_MESSAGE_LENGTH = 16_384
