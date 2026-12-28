package com.comst19.dambom.core.data.media

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import com.comst19.dambom.core.domain.model.InlineHls
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.HttpURLConnection
import java.net.HttpURLConnection.HTTP_GONE
import java.net.HttpURLConnection.HTTP_NOT_FOUND

internal fun Int.isMissingHlsResource(): Boolean = this == HTTP_NOT_FOUND || this == HTTP_GONE

@androidx.annotation.OptIn(UnstableApi::class)
internal fun HlsMediaPlaylist.firstKeyForProbe(inline: Boolean): String? {
    if (!inline) return null
    val segment = segments.firstOrNull { it.fullSegmentEncryptionKeyUri != null }
    val key = segment?.fullSegmentEncryptionKeyUri?.toHttpUrlOrNull()
    val media = segment?.url?.toHttpUrlOrNull()
    // Avoid contacting a separate key host during automatic page detection.
    return key?.takeIf { it.scheme == media?.scheme && it.host == media.host && it.port == media.port }?.toString()
}

internal fun OkHttpClient.withInlineHls(playlist: InlineHls?): OkHttpClient {
    if (playlist == null) return this
    return newBuilder()
        .addInterceptor { chain ->
            val request = chain.request()
            if (request.url.toString() != playlist.url) {
                chain.proceed(request)
            } else {
                Response
                    .Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(HttpURLConnection.HTTP_OK)
                    .message("OK")
                    .body(playlist.text.toResponseBody("application/vnd.apple.mpegurl".toMediaType()))
                    .build()
            }
        }.build()
}
