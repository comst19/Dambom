@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.comst19.dambom.core.data.download

import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import android.util.Log
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.comst19.dambom.core.data.repository.DefaultMediaDetectionRepository
import com.comst19.dambom.core.domain.model.InlineHls
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.network.fxtwitter.FxTwitterNetworkDataSource
import com.comst19.dambom.core.network.header.mediaRequestClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class StreamDownloadRuntimeTest {
    @Test
    fun localHlsPlaylistWithRemoteSegmentsBecomesPlayableMp4() {
        val baseUrl = InstrumentationRegistry.getArguments().getString("inlineHlsFixtureBaseUrl")
        assumeTrue(baseUrl != null)
        val text = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:5,\n$baseUrl/segment.jpg\n#EXT-X-ENDLIST\n"
        verifyStream("inline", "application/vnd.apple.mpegurl", fixtureBaseUrl = baseUrl, playlist = InlineHls.parse(text))
    }

    @Test
    fun inlineAes128HlsWithAvailableKeyIsDetectedAndSaved() {
        val baseUrl = InstrumentationRegistry.getArguments().getString("inlineEncryptedHlsFixtureBaseUrl")
        assumeTrue(baseUrl != null)
        val client = OkHttpClient()
        val request = Request.Builder().url("$baseUrl/playlist.m3u8").build()
        val text =
            client.newCall(request).execute().use { response ->
                check(response.isSuccessful)
                response.body
                    .string()
                    .replace("key.bin", "$baseUrl/key.bin")
                    .replace("\nplaylist", "\n$baseUrl/playlist")
            }
        val playlist = checkNotNull(InlineHls.parse(text))
        val repository = DefaultMediaDetectionRepository(client, FxTwitterNetworkDataSource(client, Json), Dispatchers.IO)
        val result = runBlocking { repository.detectInlineHls(playlist, emptyMap()) }
        val detected = (result as MediaDetectionResult.Success).candidates.single()
        verifyStream("inline", "application/vnd.apple.mpegurl", fixtureBaseUrl = baseUrl, playlist = detected.inlineHls)
    }

    @Test
    fun cancelledPreparationCanResumeAndCleanCache() =
        runBlocking {
            val baseUrl = InstrumentationRegistry.getArguments().getString("streamFixtureBaseUrl")
            assumeTrue(baseUrl != null)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val store = DownloadFileStore(context)
            val id = "prepare-cancel-${UUID.randomUUID()}"
            val output = store.partialFile(id)
            val requested = CompletableDeferred<Unit>()
            val releaseRequest = CountDownLatch(1)
            val slowClient =
                OkHttpClient
                    .Builder()
                    .addInterceptor {
                        requested.complete(Unit)
                        releaseRequest.await(15, TimeUnit.SECONDS)
                        it.proceed(it.request())
                    }.build()
            try {
                val preparing =
                    launch {
                        StreamDownloadEngine(context, slowClient, store).download(
                            id,
                            "$baseUrl/master.m3u8",
                            "application/x-mpegURL",
                            mapOf("Cookie" to "fixture=session"),
                            output,
                        ) { _, _ -> }
                    }
                try {
                    withTimeout(10_000) { requested.await() }
                } finally {
                    preparing.cancel()
                    releaseRequest.countDown()
                    preparing.cancelAndJoin()
                }
                withTimeout(30_000) {
                    StreamDownloadEngine(context, OkHttpClient(), store).download(
                        id,
                        "$baseUrl/master.m3u8",
                        "application/x-mpegURL",
                        mapOf("Cookie" to "fixture=session"),
                        output,
                    ) { _, _ -> }
                }
                assertTrue(output.isFile && output.length() > 0)
            } finally {
                releaseRequest.countDown()
                assertTrue(store.delete(id, null))
            }
        }

    @Test
    fun standardAes128HlsBecomesPlayableMp4() = verifyStream("encrypted/playlist.m3u8", "application/vnd.apple.mpegurl")

    @Test
    fun hlsWithSeparateAudioBecomesPlayableMp4() = verifyStream("master.m3u8", "application/vnd.apple.mpegurl")

    @Test
    fun hlsDownloadPreservesOpeningBeforePreferredPlaybackStart() {
        val baseUrl = InstrumentationRegistry.getArguments().getString("hlsStartFixtureBaseUrl")
        assumeTrue("Pass hlsStartFixtureBaseUrl for the red/blue HLS fixture", baseUrl != null)
        verifyStream("preferred-start.m3u8", "application/vnd.apple.mpegurl", fixtureBaseUrl = baseUrl) { metadata ->
            val frame = checkNotNull(metadata.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
            try {
                val pixel = frame.getPixel(frame.width / 2, frame.height / 2)
                assertTrue("Expected a red opening frame, got ${Integer.toHexString(pixel)}", Color.red(pixel) > 200)
                assertTrue("Expected the first segment, got ${Integer.toHexString(pixel)}", Color.blue(pixel) < 40)
            } finally {
                frame.recycle()
            }
        }
    }

    @Test
    fun hlsTransportStreamPreservesAvcDecoderConfiguration() {
        val baseUrl = InstrumentationRegistry.getArguments().getString("hlsAvcFixtureBaseUrl")
        assumeTrue("Pass hlsAvcFixtureBaseUrl for the MPEG-TS HLS fixture", baseUrl != null)
        verifyStream("annexb.m3u8", "application/vnd.apple.mpegurl", fixtureBaseUrl = baseUrl, verifyOutput = { output ->
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(output.absolutePath)
                val videoFormat =
                    (0 until extractor.trackCount)
                        .map(extractor::getTrackFormat)
                        .first { it.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC }
                assertTrue("MP4 must carry the SPS", (videoFormat.getByteBuffer("csd-0")?.remaining() ?: 0) > 4)
                assertTrue("MP4 must carry the PPS", (videoFormat.getByteBuffer("csd-1")?.remaining() ?: 0) > 4)
            } finally {
                extractor.release()
            }
        }) { metadata ->
            val frame = checkNotNull(metadata.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC))
            try {
                val pixel = frame.getPixel(frame.width * 7 / 8, frame.height / 7)
                assertTrue("Expected the cyan region in the opening frame", Color.green(pixel) > 180 && Color.blue(pixel) > 180)
            } finally {
                frame.recycle()
            }
        }
    }

    @Test
    fun dashWithSeparateAudioBecomesPlayableMp4() = verifyStream("manifest.mpd", "application/dash+xml")

    @Test
    fun hlsSelectedResolutionPreservesAudio() = verifyStream("master.m3u8", "application/vnd.apple.mpegurl", 90)

    @Test
    fun delayedHlsAndDashSegmentsDownloadFasterInParallel() =
        runBlocking {
            for ((path, mimeType) in listOf("master.m3u8" to "application/x-mpegURL", "manifest.mpd" to "application/dash+xml")) {
                val sequentialMillis = measureSegmentDownload(path, mimeType, 1)
                val parallelMillis = measureSegmentDownload(path, mimeType, 3)
                Log.i(
                    "StreamDownloadRuntime",
                    "path=$path sequentialMillis=$sequentialMillis parallelMillis=$parallelMillis",
                )
                assertTrue("$path sequential=$sequentialMillis parallel=$parallelMillis", parallelMillis < sequentialMillis)
            }
        }

    @Test
    fun interruptedHlsReusesCachedMediaWithNetworkDisabled() =
        runBlocking {
            val baseUrl = InstrumentationRegistry.getArguments().getString("streamFixtureBaseUrl")
            assumeTrue(baseUrl != null)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val store = DownloadFileStore(context)
            val id = "resume-test-${UUID.randomUUID()}"
            val output = store.partialFile(id)
            try {
                var interrupted = false
                try {
                    withTimeout(30_000) {
                        StreamDownloadEngine(context, OkHttpClient(), store).download(
                            id,
                            "$baseUrl/master.m3u8",
                            "application/vnd.apple.mpegurl",
                            mapOf("Cookie" to "fixture=session"),
                            output,
                        ) { bytes, _ -> if (bytes > 0) throw CancellationException("Simulate pause") }
                    }
                } catch (_: CancellationException) {
                    interrupted = true
                }
                assertTrue(interrupted)
                val offlineClient =
                    OkHttpClient
                        .Builder()
                        .addInterceptor {
                            throw java.io.IOException(
                                "Network must not be used on cached resume",
                            )
                        }.build()
                withTimeout(30_000) {
                    StreamDownloadEngine(context, offlineClient, store).download(
                        id,
                        "$baseUrl/master.m3u8",
                        "application/vnd.apple.mpegurl",
                        mapOf("Cookie" to "fixture=session"),
                        output,
                    ) { _, _ -> }
                }
                assertTrue(output.length() > 0)
            } finally {
                assertTrue(store.delete(id, null))
            }
        }

    private suspend fun measureSegmentDownload(
        path: String,
        mimeType: String,
        parallelism: Int,
    ): Long {
        val baseUrl = InstrumentationRegistry.getArguments().getString("streamFixtureBaseUrl")
        assumeTrue(baseUrl != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DownloadFileStore(context)
        val id = "segment-timing-${UUID.randomUUID()}"
        val cache = SimpleCache(store.streamDirectory(id), NoOpCacheEvictor(), store.streamDatabaseProvider)
        val url = "$baseUrl/$path"
        val delayedClient =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val requestPath = chain.request().url.encodedPath
                    if (!requestPath.endsWith(".m3u8") && !requestPath.endsWith(".mpd")) Thread.sleep(300)
                    chain.proceed(chain.request())
                }.build()
        val upstream = OkHttpDataSource.Factory(mediaRequestClient(delayedClient, url, mapOf("Cookie" to "fixture=session")))
        val source = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
        try {
            val request = DownloadRequest.Builder(id, android.net.Uri.parse(url)).setMimeType(mimeType).build()
            val startedAt = SystemClock.elapsedRealtime()
            withTimeout(90_000) {
                downloadStreamSegments(request, source, {}, parallelism) { _, _ -> }
            }
            assertTrue(cache.cacheSpace > 0)
            return SystemClock.elapsedRealtime() - startedAt
        } finally {
            cache.release()
            assertTrue(store.delete(id, null))
            store.streamDatabaseProvider.close()
        }
    }

    private fun verifyStream(
        path: String,
        mimeType: String,
        height: Int? = null,
        fixtureBaseUrl: String? = InstrumentationRegistry.getArguments().getString("streamFixtureBaseUrl"),
        playlist: InlineHls? = null,
        verifyOutput: (File) -> Unit = {},
        verifyFrames: (MediaMetadataRetriever) -> Unit = {},
    ) = runBlocking {
        val baseUrl = fixtureBaseUrl
        assumeTrue("Pass streamFixtureBaseUrl for a synthetic authenticated VOD fixture server", baseUrl != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = DownloadFileStore(context)
        val id = "stream-test-${UUID.randomUUID()}"
        val output = store.partialFile(id)
        val delayMillis =
            InstrumentationRegistry.getArguments().getString("segmentRequestDelayMillis")?.toLong() ?: 0L
        val activeRequests = AtomicInteger()
        val maximumRequests = AtomicInteger()
        val client =
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val path = chain.request().url.encodedPath
                    if (delayMillis == 0L || path.endsWith(".m3u8") || path.endsWith(".mpd")) {
                        return@addInterceptor chain.proceed(chain.request())
                    }
                    maximumRequests.accumulateAndGet(activeRequests.incrementAndGet(), ::maxOf)
                    try {
                        Thread.sleep(delayMillis)
                        chain.proceed(chain.request())
                    } finally {
                        activeRequests.decrementAndGet()
                    }
                }.build()
        try {
            var receivedBytes = 0L
            if (playlist != null) store.playlistFile(id).writeText(playlist.text)
            val startedAt = SystemClock.elapsedRealtime()
            withTimeout(90_000) {
                StreamDownloadEngine(context, client, store).download(
                    id,
                    playlist?.url ?: "$baseUrl/$path",
                    mimeType,
                    mapOf("Cookie" to "fixture=session"),
                    output,
                    videoHeight = height,
                ) { bytes, _ -> receivedBytes = maxOf(receivedBytes, bytes) }
            }
            Log.i(
                "StreamDownloadRuntime",
                "path=$path delayMillis=$delayMillis elapsedMillis=${SystemClock.elapsedRealtime() - startedAt} " +
                    "maximumRequests=${maximumRequests.get()} outputBytes=${output.length()}",
            )
            if (delayMillis > 0L) assertTrue(maximumRequests.get() in 2..3)
            assertEquals(0, activeRequests.get())
            assertTrue(receivedBytes > 0L)
            assertTrue(output.isFile && output.length() > 0L)
            verifyOutput(output)
            val metadata = MediaMetadataRetriever()
            try {
                metadata.setDataSource(output.absolutePath)
                assertEquals("yes", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                assertEquals("yes", metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                if (height !=
                    null
                ) {
                    assertEquals(height.toString(), metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                }
                assertTrue(checkNotNull(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong() >= 3_000)
                verifyFrames(metadata)
            } finally {
                metadata.release()
            }
        } finally {
            assertTrue(store.delete(id, null))
        }
    }
}
