@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.comst19.dambom.core.data.download

import android.content.Context
import androidx.core.net.toUri
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StreamRequestRetryTest {
    private val id = "retry-test-${UUID.randomUUID()}"
    private val attempts = AtomicInteger()
    private val server = MockWebServer()
    private lateinit var store: DownloadFileStore
    private lateinit var cache: SimpleCache

    @Before
    fun setUp() {
        store = DownloadFileStore(ApplicationProvider.getApplicationContext<Context>())
        cache = SimpleCache(store.streamDirectory(id), NoOpCacheEvictor(), store.streamDatabaseProvider)
    }

    @After
    fun tearDown() {
        cache.release()
        store.delete(id, null)
        store.streamDatabaseProvider.close()
        server.shutdown()
    }

    @Test
    fun `temporary segment errors do not fail the whole stream`() {
        download(listOf(429, 503))
        assertEquals(3, attempts.get())
    }

    @Test
    fun `missing segment fails without another request`() {
        val failure =
            assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) { download(listOf(404)) }
        assertEquals(404, failure.responseCode)
        assertEquals(1, attempts.get())
    }

    @Test
    fun `persistent server error stops after the retry limit`() {
        val failure =
            assertThrows(HttpDataSource.InvalidResponseCodeException::class.java) { download(List(10) { 503 }) }
        assertEquals(503, failure.responseCode)
        assertEquals(4, attempts.get())
    }

    private fun download(failures: List<Int>) =
        runBlocking {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val body = if (request.path == "/playlist.m3u8") PLAYLIST else "segment"
                        val code =
                            if (request.path == "/2.jpg") failures.getOrNull(attempts.getAndIncrement()) else null
                        return MockResponse().setResponseCode(code ?: 200).setBody(body)
                    }
                }
            val client = OkHttpClient().withStreamRetry(baseDelayMillis = 1L)
            val source =
                CacheDataSource
                    .Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(client))
            val request =
                DownloadRequest
                    .Builder(id, server.url("/playlist.m3u8").toString().toUri())
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build()
            downloadStreamSegments(request, source, {}) { _, _ -> }
        }
}

private const val PLAYLIST =
    "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXTINF:1,\n1.jpg\n#EXTINF:1,\n2.jpg\n#EXTINF:1,\n3.jpg\n#EXT-X-ENDLIST\n"
