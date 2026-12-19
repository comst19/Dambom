package com.comst19.dambom.core.network.fxtwitter

import com.comst19.dambom.core.common.net.xPost
import com.comst19.dambom.core.network.fxtwitter.model.FxAuthor
import com.comst19.dambom.core.network.fxtwitter.model.FxTweet
import com.comst19.dambom.core.network.fxtwitter.model.FxTwitterResponse
import com.comst19.dambom.core.network.fxtwitter.model.FxVideoFormat
import com.comst19.dambom.core.network.fxtwitter.model.VxTwitterResponse
import com.comst19.dambom.core.network.okhttp.executeCancellable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.inject.Inject

class FxTwitterNetworkDataSource
    @Inject
    constructor(
        private val client: OkHttpClient,
        private val json: Json,
    ) {
        private val fallbackClient =
            client
                .newBuilder()
                .followRedirects(false)
                .callTimeout(FALLBACK_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()

        suspend fun detect(
            url: String,
            allowPublicFallback: Boolean = false,
        ): FxTwitterNetworkResult? {
            val (handle, statusId) = url.xPost() ?: return null
            return try {
                fetch("i", statusId)
                    ?: handle
                        .takeIf { !it.equals("i", ignoreCase = true) && X_HANDLE_REGEX.matches(it) }
                        ?.let { fetch(it, statusId) }
                    ?: statusId.takeIf { allowPublicFallback }?.let { fetchFallback(it) }
                    ?: unsupported(FxTwitterNetworkFailure.NO_MEDIA)
            } catch (_: IOException) {
                unsupported(FxTwitterNetworkFailure.NETWORK_ERROR)
            } catch (_: SerializationException) {
                unsupported(FxTwitterNetworkFailure.UNSUPPORTED_FORMAT)
            }
        }

        private suspend fun fetch(
            handle: String,
            statusId: String,
        ): FxTwitterNetworkResult? =
            client.fetchMetadata("$FXTWITTER_BASE_URL/$handle/status/$statusId") { body ->
                json.decodeFromString<FxTwitterResponse>(body).toNetworkResult()
            }

        private suspend fun fetchFallback(statusId: String): FxTwitterNetworkResult? =
            fallbackClient.fetchMetadata("$VXTWITTER_BASE_URL/i/status/$statusId") { body ->
                json
                    .decodeFromString<VxTwitterResponse>(body)
                    .originalTweet(statusId)
                    ?.toNetworkResult()
                    ?: unsupported(FxTwitterNetworkFailure.NO_MEDIA)
            }

        private suspend fun OkHttpClient.fetchMetadata(
            url: String,
            decode: (String) -> FxTwitterNetworkResult,
        ): FxTwitterNetworkResult? =
            newCall(buildRequest(url)).executeCancellable { response ->
                when {
                    response.code == HTTP_UNAUTHORIZED || response.code == HTTP_FORBIDDEN -> {
                        unsupported(FxTwitterNetworkFailure.ACCESS_RESTRICTED)
                    }

                    response.code == HTTP_NOT_FOUND -> {
                        null
                    }

                    !response.isSuccessful -> {
                        unsupported(FxTwitterNetworkFailure.NETWORK_ERROR)
                    }

                    else -> {
                        val body = response.body
                        if (
                            body.contentLength() > MAX_METADATA_BYTES ||
                            body.source().request(MAX_METADATA_BYTES + 1)
                        ) {
                            unsupported(FxTwitterNetworkFailure.UNSUPPORTED_FORMAT)
                        } else {
                            decode(body.string())
                        }
                    }
                }
            }
    }

private fun buildRequest(url: String): Request =
    Request
        .Builder()
        .url(url)
        .header("Accept", "application/json")
        .header("User-Agent", FXTWITTER_USER_AGENT)
        .build()

private fun FxTwitterResponse.toNetworkResult(): FxTwitterNetworkResult =
    when (message) {
        FX_PRIVATE_TWEET -> unsupported(FxTwitterNetworkFailure.ACCESS_RESTRICTED)
        FX_NOT_FOUND -> unsupported(FxTwitterNetworkFailure.NO_MEDIA)
        else -> tweet?.toNetworkResult() ?: unsupported(FxTwitterNetworkFailure.NO_MEDIA)
    }

private fun FxTweet.toNetworkResult(): FxTwitterNetworkResult {
    val videos = toNetworkVideos()
    return if (videos.isEmpty()) {
        unsupported(FxTwitterNetworkFailure.NO_MEDIA)
    } else {
        FxTwitterNetworkResult.Success(
            pageTitle = author.displayName(),
            videos = videos,
        )
    }
}

private fun FxTweet.toNetworkVideos(): List<FxTwitterNetworkVideo> {
    val videoTitle =
        text
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .take(MAX_X_TITLE_LENGTH)
            .ifBlank(author::displayName)
    return media
        ?.videos
        .orEmpty()
        .mapNotNull { video ->
            val variants =
                video.formats
                    .filter { format -> format.container.equals("mp4", ignoreCase = true) }
                    .ifEmpty {
                        listOf(
                            FxVideoFormat(
                                url = video.url,
                                width = video.width,
                                height = video.height,
                            ),
                        )
                    }.mapNotNull(FxVideoFormat::toNetworkVariant)
                    .distinctBy(FxTwitterNetworkVariant::url)
                    .sortedWith(
                        compareByDescending<FxTwitterNetworkVariant> { variant -> variant.pixelCount }
                            .thenByDescending { variant -> variant.bitrate ?: 0L },
                    )
            if (variants.isEmpty()) {
                null
            } else {
                FxTwitterNetworkVideo(
                    sourceUrl = video.url,
                    title = videoTitle,
                    thumbnailUrl = video.thumbnailUrl?.takeIf { it.mediaUri(X_THUMBNAIL_HOST) != null },
                    variants = variants,
                )
            }
        }
}

private fun String.mediaUri(host: String): URI? =
    runCatching { URI(this) }.getOrNull()?.takeIf { uri ->
        uri.scheme.equals("https", true) &&
            uri.host.equals(host, true) &&
            uri.rawUserInfo == null &&
            (uri.port == -1 || uri.port == HTTPS_PORT)
    }

private fun FxVideoFormat.toNetworkVariant(): FxTwitterNetworkVariant? {
    val uri = url.mediaUri(X_MEDIA_HOST)?.takeIf { it.path.endsWith(".mp4", ignoreCase = true) } ?: return null
    val dimensions = VIDEO_DIMENSIONS_REGEX.find(uri.path)
    return FxTwitterNetworkVariant(
        url = url,
        width = width ?: dimensions?.groupValues?.get(1)?.toIntOrNull(),
        height = height ?: dimensions?.groupValues?.get(2)?.toIntOrNull(),
        bitrate = bitrate,
        size = size,
    )
}

private val FxTwitterNetworkVariant.pixelCount: Long
    get() = (width ?: 0).toLong() * (height ?: 0).toLong()

private fun FxAuthor.displayName(): String = "$name (@$screenName)"

private fun unsupported(reason: FxTwitterNetworkFailure) = FxTwitterNetworkResult.Unsupported(reason)

private val WHITESPACE_REGEX = Regex("\\s+")
private val X_HANDLE_REGEX = Regex("[A-Za-z0-9_]{1,15}")
private val VIDEO_DIMENSIONS_REGEX = Regex("/vid/(?:[a-zA-Z0-9_-]+/)?(\\d+)x(\\d+)/")
private const val X_MEDIA_HOST = "video.twimg.com"
private const val X_THUMBNAIL_HOST = "pbs.twimg.com"
private const val HTTPS_PORT = 443
private const val FXTWITTER_BASE_URL = "https://api.fxtwitter.com"
private const val VXTWITTER_BASE_URL = "https://api.vxtwitter.com"
private const val FALLBACK_TIMEOUT_SECONDS = 4L
private const val FXTWITTER_USER_AGENT = "Dambom/1.0 (public-video-metadata)"
private const val FX_PRIVATE_TWEET = "PRIVATE_TWEET"
private const val FX_NOT_FOUND = "NOT_FOUND"
private const val MAX_X_TITLE_LENGTH = 80
private const val MAX_METADATA_BYTES = 1024L * 1024
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404
