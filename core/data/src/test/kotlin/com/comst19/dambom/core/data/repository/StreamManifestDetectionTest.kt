package com.comst19.dambom.core.data.repository

import com.comst19.dambom.core.domain.model.InlineHls
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.network.fxtwitter.FxTwitterNetworkDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StreamManifestDetectionTest {
    @Test
    fun `inline HLS excludes a missing key but keeps available or temporarily unreachable keys`() =
        runTest {
            MockWebServer().use { server ->
                val key = server.url("/key")
                val segment = server.url("/video.jpg")
                val text =
                    VOD
                        .replace("#EXTINF", "#EXT-X-KEY:METHOD=AES-128,URI=\"$key\"\n#EXTINF")
                        .replace("segment.ts", segment.toString())
                val playlist = checkNotNull(InlineHls.parse(text))
                val client = OkHttpClient()
                val repository =
                    DefaultMediaDetectionRepository(client, FxTwitterNetworkDataSource(client, Json), Dispatchers.IO)
                val headers = mapOf("Origin" to "https://page.example", "Cookie" to "private")
                for (code in listOf(404, 410, 503, 200)) {
                    server.enqueue(MockResponse().setResponseCode(code).setBody("0123456789abcdef"))
                    val result = repository.detectInlineHls(playlist, headers)
                    if (code == 404 || code == 410) {
                        assertEquals(MediaDetectionResult.Unsupported(UnsupportedReason.HLS_KEY_UNAVAILABLE), result)
                    } else {
                        assertEquals(playlist, (result as MediaDetectionResult.Success).candidates.single().inlineHls)
                    }
                    val request = server.takeRequest()
                    assertEquals("/key", request.path)
                    assertEquals("https://page.example", request.getHeader("Origin"))
                    assertEquals(null, request.getHeader("Cookie"))
                }
                assertEquals(4, server.requestCount)
            }
        }

    @Test
    fun `inline HLS keeps the playlist and rejects live protected or unusable sources`() =
        runTest {
            val client = OkHttpClient()
            val repository =
                DefaultMediaDetectionRepository(client, FxTwitterNetworkDataSource(client, Json), Dispatchers.IO)
            val vod = VOD.replace("segment.ts", "https://example.org/part.jpg")

            suspend fun detect(text: String): MediaDetectionResult {
                val playlist = checkNotNull(InlineHls.parse(text))
                return repository.detectInlineHls(playlist, emptyMap())
            }

            val candidate = (detect(vod) as MediaDetectionResult.Success).candidates.single()
            assertEquals(vod, candidate.inlineHls?.text)
            assertEquals(candidate.url, candidate.inlineHls?.url)
            for (invalid in listOf(VOD, vod.replace("https:", "file:"), vod.replace("#EXT-X-ENDLIST", ""))) {
                assertEquals(MediaDetectionResult.Unsupported(UnsupportedReason.UNSUPPORTED_FORMAT), detect(invalid))
            }
            val protected = vod.replace("#EXTINF", "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\"\n#EXTINF")
            assertEquals(MediaDetectionResult.Unsupported(UnsupportedReason.DRM_PROTECTED), detect(protected))
        }

    @Test
    fun `metadata and escaped JSON media URLs are discovered`() {
        val html =
            "<meta property='og:video' content='/stream'>" +
                """<script>{"contentUrl":"https:\/\/cdn.example.com\/master.m3u8"}</script>"""
        val result = parseHtmlMedia("https://example.com/page", html) as MediaDetectionResult.Success
        val expected = setOf("https://example.com/stream", "https://cdn.example.com/master.m3u8")
        assertEquals(expected, result.candidates.map { it.url }.toSet())
    }

    @Test
    fun `extensionless HLS is sniffed and request context retained`() =
        runTest {
            MockWebServer().use { server ->
                server.start()
                server.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody(VOD))
                val client = OkHttpClient()
                val source = FxTwitterNetworkDataSource(client, Json)
                val repository = DefaultMediaDetectionRepository(client, source, Dispatchers.IO)
                val headers = mapOf("Cookie" to "session=test")
                val result = repository.detectRequest(server.url("/stream").toString(), headers)
                assertTrue(result is MediaDetectionResult.Success)
                val candidate = (result as MediaDetectionResult.Success).candidates.single()
                assertEquals("application/x-mpegURL", candidate.mimeType)
                assertEquals("session=test", candidate.requestHeaders["cookie"])
                assertEquals("session=test", server.takeRequest().getHeader("Cookie"))
            }
        }

    @Test
    fun `mixed candidates keep page order and metadata when the stream probe budget runs out`() =
        runTest {
            MockWebServer().use { server ->
                server.start()
                val html =
                    buildString {
                        append("<video src='/first.mp4'></video>")
                        append("<video src='/intro.m3u8' title='Intro clip' poster='/cover.jpg'></video>")
                        append("<video src='/middle.mp4'></video>")
                        repeat(20) { append("<video src='/missing-$it.m3u8'></video>") }
                        append("<video src='/last.mp4'></video>")
                    }
                server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(html))
                server.enqueue(MockResponse().setBody(VOD))
                repeat(20) { server.enqueue(MockResponse().setResponseCode(404)) }

                val client = OkHttpClient()
                val source = FxTwitterNetworkDataSource(client, Json)
                val repository = DefaultMediaDetectionRepository(client, source, Dispatchers.IO)
                val result = repository.detect(server.url("/page").toString()) as MediaDetectionResult.Success

                assertEquals(17, server.requestCount)
                assertEquals(
                    listOf("/first.mp4", "/intro.m3u8", "/middle.mp4", "/last.mp4").map { server.url(it).toString() },
                    result.candidates.map { it.url },
                )
                assertEquals("Intro clip", result.candidates[1].title)
                assertEquals(server.url("/cover.jpg").toString(), result.candidates[1].thumbnailUrl)
            }
        }

    @Test
    fun `live HLS is rejected instead of downloading a partial broadcast`() {
        val mime = "application/x-mpegURL"
        val body = VOD.replace("#EXT-X-ENDLIST", "").toResponseBody()
        assertTrue(detectStreamManifest("https://example.com/live", mime, body) is MediaDetectionResult.Unsupported)
    }

    @Test
    fun `master playlist remains whole to preserve separate audio renditions`() {
        val playlist =
            """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="English",URI="audio.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=100000,RESOLUTION=320x180,AUDIO="audio"
            video.m3u8
            """.trimIndent()
        val body = playlist.toResponseBody()
        val result =
            detectStreamManifest(
                "https://example.com/master",
                "application/x-mpegURL",
                body,
            ) as MediaDetectionResult.Success
        val candidate = result.candidates.single()
        assertEquals("https://example.com/master", candidate.url)
        assertEquals(180, candidate.downloadVariants.single().videoHeight)
        assertEquals("https://example.com/master#dambom-height=180", candidate.downloadVariants.single().selectionId)
    }

    @Test
    fun `html discovers manifests and extensionless video source`() {
        val result =
            parseHtmlMedia(
                "https://example.com/page",
                "<video src='/stream'></video><source src='/master.m3u8'>",
            ) as MediaDetectionResult.Success
        val expected = setOf("https://example.com/stream", "https://example.com/master.m3u8")
        assertEquals(expected, result.candidates.map { it.url }.toSet())
    }
}

private const val VOD = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\nsegment.ts\n#EXT-X-ENDLIST\n"
