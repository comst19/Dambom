package com.comst19.dambom.core.data.media

import com.comst19.dambom.core.domain.model.InlineHls
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.HttpURLConnection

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
