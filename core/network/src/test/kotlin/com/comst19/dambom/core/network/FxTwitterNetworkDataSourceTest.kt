package com.comst19.dambom.core.network

import com.comst19.dambom.core.network.fxtwitter.FxTwitterNetworkDataSource
import com.comst19.dambom.core.network.fxtwitter.FxTwitterNetworkFailure
import com.comst19.dambom.core.network.fxtwitter.FxTwitterNetworkResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FxTwitterNetworkDataSourceTest {
    @Test
    fun `cancelling metadata detection cancels the http call`() =
        runTest {
            val server = MockWebServer().apply { start() }
            try {
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                val client =
                    OkHttpClient
                        .Builder()
                        .addInterceptor { chain ->
                            chain.proceed(
                                chain
                                    .request()
                                    .newBuilder()
                                    .url(server.url("/i/status/123"))
                                    .build(),
                            )
                        }.build()
                val dataSource = FxTwitterNetworkDataSource(client, Json)
                val detection = launch(Dispatchers.IO) { dataSource.detect("https://x.com/test/status/123") }
                server.takeRequest()

                detection.cancelAndJoin()

                assertTrue(detection.isCancelled)
            } finally {
                server.shutdown()
            }
        }

    @Test
    fun `no video or restricted access does not contact another provider`() =
        runTest {
            val restricted = FxTwitterNetworkResult.Unsupported(FxTwitterNetworkFailure.ACCESS_RESTRICTED)
            val missing = FxTwitterNetworkResult.Unsupported(FxTwitterNetworkFailure.NO_MEDIA)
            val responses =
                listOf(
                    MockResponse().setResponseCode(401) to restricted,
                    MockResponse().setResponseCode(403) to restricted,
                    MockResponse().setBody("""{"code":403,"message":"PRIVATE_TWEET"}""") to restricted,
                    MockResponse().setBody(VALID_JSON) to missing,
                )
            for ((response, expected) in responses) {
                MockWebServer().use { server ->
                    server.start()
                    server.enqueue(response)
                    server.enqueue(MockResponse().setResponseCode(500))
                    assertEquals(expected, detectLink(server))
                    assertEquals(1, server.requestCount)
                }
            }
        }

    @Test
    fun `fallback ignores unrelated posts quoted media and untrusted video URLs`() =
        runTest {
            val otherPost = VX_JSON.replace("\"tweetID\":\"123\"", "\"tweetID\":\"456\"")
            val invalid =
                listOf(
                    otherPost,
                    VX_JSON.replace("\"type\":\"video\"", "\"type\":\"image\""),
                    VX_JSON.replace("https://video.twimg.com", "http://video.twimg.com"),
                    VX_JSON.replace("video.twimg.com", "video.twimg.com.example.org"),
                    VX_JSON.replace("video.twimg.com", "user@video.twimg.com"),
                    VX_JSON.replace("video.mp4", "video.m3u8"),
                )
            MockWebServer().use { server ->
                server.start()
                val missing = FxTwitterNetworkResult.Unsupported(FxTwitterNetworkFailure.NO_MEDIA)
                for (body in invalid) {
                    server.enqueue(MockResponse().setResponseCode(404))
                    server.enqueue(MockResponse().setBody(body))
                    assertEquals(missing, detectLink(server))
                }
                assertEquals(2 * invalid.size, server.requestCount)
            }
        }

    @Test
    fun `fallback cannot redirect a post id and never loads an offsite thumbnail`() =
        runTest {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(MockResponse().setResponseCode(404))
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/other")))
                server.enqueue(MockResponse().setResponseCode(404))
                server.enqueue(MockResponse().setBody(VX_JSON))
                val error = FxTwitterNetworkResult.Unsupported(FxTwitterNetworkFailure.NETWORK_ERROR)
                assertEquals(error, detectLink(server))
                assertEquals(2, server.requestCount)
                val result = detectLink(server) as FxTwitterNetworkResult.Success
                val video = result.videos.single()
                assertEquals(null, video.thumbnailUrl)
                assertEquals("https://video.twimg.com/video.mp4", video.variants.single().url)
            }
        }

    private suspend fun detectLink(server: MockWebServer): FxTwitterNetworkResult? {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
                }.build()
        return FxTwitterNetworkDataSource(client, Json { ignoreUnknownKeys = true })
            .detect("https://x.com/i/status/123", allowPublicFallback = true)
    }

    @Test
    fun `metadata at limit remains readable`() =
        runTest {
            val body = TrackingBody(VALID_JSON.padEnd(LIMIT), LIMIT.toLong())

            assertEquals(FxTwitterNetworkResult.Unsupported(FxTwitterNetworkFailure.NO_MEDIA), detect(body))
            assertTrue(body.closed)
        }

    @Test
    fun `oversized metadata is rejected regardless of declared length`() =
        runTest {
            for (declaredLength in listOf(-1L, 1L, LIMIT.toLong() + 1)) {
                val body = TrackingBody(VALID_JSON.padEnd(LIMIT * 2), declaredLength)

                assertEquals(
                    FxTwitterNetworkResult.Unsupported(FxTwitterNetworkFailure.UNSUPPORTED_FORMAT),
                    detect(body),
                )
                assertTrue(body.closed)
                assertTrue(body.bytesRead < LIMIT * 2)
                if (declaredLength > LIMIT) assertEquals(0L, body.bytesRead)
            }
        }

    private suspend fun detect(body: ResponseBody): FxTwitterNetworkResult? {
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    Response
                        .Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body)
                        .build()
                }.build()
        return FxTwitterNetworkDataSource(client, Json).detect("https://x.com/test/status/123")
    }

    private class TrackingBody(
        content: String,
        private val declaredLength: Long,
    ) : ResponseBody() {
        var closed = false
        var bytesRead = 0L
        private val input =
            object : ForwardingSource(Buffer().writeUtf8(content)) {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long = super.read(sink, byteCount).also { if (it > 0) bytesRead += it }

                override fun close() {
                    closed = true
                    super.close()
                }
            }.buffer()

        override fun contentType() = "application/json".toMediaType()

        override fun contentLength() = declaredLength

        override fun source() = input
    }

    private companion object {
        const val VX_JSON = """
            {
              "tweetID":"123","user_name":"Example","user_screen_name":"example",
              "media_extended":[
                {"type":"video","url":"https://video.twimg.com/video.mp4","thumbnail_url":"https://example.org/cover.jpg"}
              ],
              "qrt":{"media_extended":[{"type":"video","url":"https://video.twimg.com/other.mp4"}]}
            }
        """
        const val LIMIT = 1024 * 1024
        const val VALID_JSON = "{\"code\":200,\"message\":\"OK\"}"
    }
}
