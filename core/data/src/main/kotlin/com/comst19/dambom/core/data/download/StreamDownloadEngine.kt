@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.comst19.dambom.core.data.download

import android.content.Context
import android.system.ErrnoException
import android.system.OsConstants
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.Clock
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import androidx.media3.exoplayer.offline.DownloadHelper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.comst19.dambom.core.common.util.VideoExportGate
import com.comst19.dambom.core.data.media.isMissingHlsResource
import com.comst19.dambom.core.data.media.withInlineHls
import com.comst19.dambom.core.domain.model.DownloadFailureReason
import com.comst19.dambom.core.domain.model.InlineHls
import com.comst19.dambom.core.network.header.mediaRequestClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

internal class StreamDownloadEngine(
    private val context: Context,
    private val client: OkHttpClient,
    private val fileStore: DownloadFileStore,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val exportGate: VideoExportGate = VideoExportGate.shared,
    private val networkSession: DownloadNetworkSession? = null,
) {
    // Keep the transfer boundary explicit for worker and instrumentation callers.
    @Suppress("LongParameterList")
    suspend fun download(
        id: String,
        url: String,
        mimeType: String,
        headers: Map<String, String>,
        output: File,
        videoHeight: Int? = null,
        onProgress: suspend (Long, Long?) -> Unit,
    ) = withContext(ioDispatcher) {
        val cache = SimpleCache(fileStore.streamDirectory(id), NoOpCacheEvictor(), fileStore.streamDatabaseProvider)
        var completed = false
        var playlist: InlineHls? = null
        try {
            requireSpaceFor(STREAM_SPACE_CHECK_BYTES)
            playlist =
                if (url.startsWith(InlineHls.BASE_URL)) {
                    InlineHls.parse(fileStore.playlistFile(id).readText())?.takeIf { it.url == url }
                        ?: throw IOException("Invalid local HLS playlist")
                } else {
                    null
                }
            val streamClient = mediaRequestClient(client, url, headers).withInlineHls(playlist).withStreamRetry()
            val upstream = OkHttpDataSource.Factory(streamClient.bindToNetworkCallFactory(networkSession))
            val downloadSource = CacheDataSource.Factory().setCache(cache).setUpstreamDataSourceFactory(upstream)
            val item =
                MediaItem
                    .Builder()
                    .setMediaId(id)
                    .setUri(url.toUri())
                    .setMimeType(streamMimeType(url, mimeType) ?: mimeType)
                    .build()
            val request = prepareRequest(id, item, downloadSource, videoHeight)
            downloadStreamSegments(
                request,
                downloadSource,
                { requireSpaceFor(STREAM_SPACE_CHECK_BYTES) },
                ioDispatcher = ioDispatcher,
                onProgress = onProgress,
            )
            requireSpaceFor(cache.cacheSpace)
            onProgress(cache.cacheSpace, null)
            val cachedSource =
                CacheDataSource
                    .Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(null)
                    .setCacheWriteDataSinkFactory(null)
            output.delete()
            exportGate.run { export(request.toMediaItem(), cachedSource, output) }
            requireCompletedOutput(output)
            completed = true
        } catch (failure: IOException) {
            throw classifyStreamFailure(failure, playlist)
        } catch (failure: ExportException) {
            throw classifyStreamFailure(failure, playlist)
        } finally {
            if (!completed) output.delete()
            cache.release()
        }
    }

    private suspend fun prepareRequest(
        id: String,
        item: MediaItem,
        source: DataSource.Factory,
        videoHeight: Int?,
    ): DownloadRequest =
        withContext(Dispatchers.Main.immediate) {
            val helper =
                DownloadHelper
                    .Factory()
                    .setDataSourceFactory(source)
                    .setRenderersFactory(DefaultRenderersFactory(context))
                    .setTrackSelectionParameters(
                        DownloadHelper.DEFAULT_TRACK_SELECTOR_PARAMETERS
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .setTrackTypeDisabled(C.TRACK_TYPE_METADATA, true)
                            .apply {
                                if (videoHeight != null) {
                                    setMaxVideoSize(Int.MAX_VALUE, videoHeight)
                                    setExceedVideoConstraintsIfNecessary(false)
                                }
                            }.build(),
                    ).create(item)
            try {
                suspendCancellableCoroutine { continuation ->
                    helper.prepare(
                        object : DownloadHelper.Callback {
                            // Complete the suspended caller when third-party callback processing fails.
                            @Suppress("TooGenericExceptionCaught")
                            override fun onPrepared(
                                helper: DownloadHelper,
                                tracksInfoAvailable: Boolean,
                            ) {
                                if (!continuation.isActive) return
                                try {
                                    val request = preparedRequest(id, helper, tracksInfoAvailable)
                                    continuation.resume(request)
                                } catch (failure: Exception) {
                                    continuation.resumeWithException(failure)
                                }
                            }

                            override fun onPrepareError(
                                helper: DownloadHelper,
                                e: IOException,
                            ) {
                                if (continuation.isActive) continuation.resumeWithException(e)
                            }
                        },
                    )
                }
            } finally {
                helper.release()
            }
        }

    private fun requireSpaceFor(byteCount: Long) {
        if (!fileStore.hasSpaceFor(byteCount)) {
            throw StreamDownloadException(DownloadFailureReason.INSUFFICIENT_STORAGE)
        }
    }

    private fun requireCompletedOutput(output: File) {
        if (!output.isFile || output.length() == 0L) {
            throw StreamDownloadException(DownloadFailureReason.UNSUPPORTED_FORMAT)
        }
    }

    private fun preparedRequest(
        id: String,
        helper: DownloadHelper,
        tracksInfoAvailable: Boolean,
    ): DownloadRequest {
        if (!tracksInfoAvailable || helper.periodCount == 0) {
            throw StreamDownloadException(DownloadFailureReason.UNSUPPORTED_FORMAT)
        }
        requireClearTracks(helper)
        val request = helper.getDownloadRequest(id, null)
        if (request.streamKeys.isEmpty()) {
            throw StreamDownloadException(DownloadFailureReason.UNSUPPORTED_FORMAT)
        }
        return request
    }

    private fun requireClearTracks(helper: DownloadHelper) {
        for (period in 0 until helper.periodCount) {
            val groups = helper.getTrackGroups(period)
            for (group in 0 until groups.length) {
                val tracks = groups[group]
                for (track in 0 until tracks.length) {
                    requireClearFormat(tracks.getFormat(track))
                }
            }
        }
    }

    private fun requireClearFormat(format: androidx.media3.common.Format) {
        if (format.drmInitData != null) throw StreamDownloadException(DownloadFailureReason.DRM_PROTECTED)
    }

    private suspend fun export(
        item: MediaItem,
        source: DataSource.Factory,
        output: File,
    ) = runWithStorageMonitor(
        dispatcher = ioDispatcher,
        interval = STREAM_CHECKPOINT_INTERVAL,
        checkSpace = { requireSpaceFor(STREAM_SPACE_CHECK_BYTES) },
    ) {
        exportOnMain(item, source, output)
    }

    private suspend fun exportOnMain(
        item: MediaItem,
        source: DataSource.Factory,
        output: File,
    ) = withContext(Dispatchers.Main.immediate) {
        val mediaSourceFactory = DefaultMediaSourceFactory(context).setDataSourceFactory(source)
        val exportSourceFactory =
            if (item.localConfiguration?.mimeType == MimeTypes.APPLICATION_M3U8) {
                object : MediaSource.Factory by mediaSourceFactory {
                    override fun createMediaSource(mediaItem: MediaItem): MediaSource =
                        HlsExportMediaSource(mediaSourceFactory.createMediaSource(mediaItem))
                }
            } else {
                mediaSourceFactory
            }
        val assetLoader =
            ExoPlayerAssetLoader.Factory(
                context,
                DefaultDecoderFactory.Builder(context).build(),
                Clock.DEFAULT,
                exportSourceFactory,
            )
        val transformer =
            Transformer
                .Builder(context)
                .setAssetLoaderFactory(assetLoader)
                .setMuxerFactory(StreamMp4MuxerFactory())
                .build()
        try {
            suspendCancellableCoroutine { continuation ->
                transformer.addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(
                            composition: Composition,
                            exportResult: ExportResult,
                        ) {
                            if (continuation.isActive) continuation.resume(Unit)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            if (continuation.isActive) continuation.resumeWithException(exportException)
                        }
                    },
                )
                transformer.start(EditedMediaItem.Builder(item).build(), output.absolutePath)
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { transformer.cancel() }
        }
    }
}

internal fun streamMimeType(
    url: String,
    mimeType: String?,
): String? {
    val mime = mimeType?.substringBefore(';')?.trim()?.lowercase()
    return when {
        mime in HLS_MIME_TYPES -> MimeTypes.APPLICATION_M3U8
        mime == MimeTypes.APPLICATION_MPD -> MimeTypes.APPLICATION_MPD
        url.substringBefore('?').substringBefore('#').endsWith(".m3u8", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8
        url.substringBefore('?').substringBefore('#').endsWith(".mpd", ignoreCase = true) -> MimeTypes.APPLICATION_MPD
        else -> null
    }
}

internal fun classifyStreamFailure(
    failure: Exception,
    playlist: InlineHls? = null,
): Exception {
    val causes = generateSequence<Throwable>(failure) { it.cause }.take(MAX_CAUSE_DEPTH).toList()
    val streamFailure = causes.filterIsInstance<StreamDownloadException>().firstOrNull()
    val httpFailure = causes.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
    val cacheFailure = causes.filterIsInstance<CacheDataSink.CacheDataSinkException>().firstOrNull()
    return when {
        streamFailure != null -> {
            streamFailure
        }

        causes.any { it is ErrnoException && it.errno == OsConstants.ENOSPC } -> {
            StreamDownloadException(DownloadFailureReason.INSUFFICIENT_STORAGE, failure)
        }

        httpFailure != null -> {
            val reason =
                when {
                    httpFailure.responseCode in ACCESS_RESTRICTED_HTTP_CODES -> DownloadFailureReason.ACCESS_RESTRICTED
                    httpFailure.isMissingKey(playlist) -> DownloadFailureReason.HLS_KEY_UNAVAILABLE
                    else -> DownloadFailureReason.SERVER
                }
            StreamDownloadException(reason, failure)
        }

        cacheFailure != null -> {
            StreamDownloadException(cacheFailure.storageFailureReason(), failure)
        }

        causes.any { it is DownloadHelper.LiveContentUnsupportedException || it is ParserException } -> {
            StreamDownloadException(DownloadFailureReason.UNSUPPORTED_FORMAT, failure)
        }

        failure is IOException -> {
            failure
        }

        else -> {
            StreamDownloadException(DownloadFailureReason.UNSUPPORTED_FORMAT, failure)
        }
    }
}

private fun HttpDataSource.InvalidResponseCodeException.isMissingKey(playlist: InlineHls?): Boolean {
    if (playlist == null || !responseCode.isMissingHlsResource()) return false
    val media = HlsPlaylistParser().parse(playlist.url.toUri(), playlist.text.byteInputStream()) as? HlsMediaPlaylist
    val uri = dataSpec.uri.toString()
    return media?.segments?.any { it.fullSegmentEncryptionKeyUri == uri } == true
}

internal class StreamDownloadException(
    val reason: DownloadFailureReason,
    cause: Throwable? = null,
) : IOException(cause)

internal suspend fun <T> runWithStorageMonitor(
    dispatcher: CoroutineDispatcher,
    interval: Duration,
    checkSpace: () -> Unit,
    block: suspend () -> T,
): T =
    coroutineScope {
        val storageMonitor =
            launch(dispatcher) {
                while (true) {
                    delay(interval)
                    checkSpace()
                }
            }
        try {
            block()
        } finally {
            storageMonitor.cancel()
        }
    }

private val HLS_MIME_TYPES =
    setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl")
private val ACCESS_RESTRICTED_HTTP_CODES = setOf(HTTP_UNAUTHORIZED, HTTP_FORBIDDEN)
private const val STREAM_SPACE_CHECK_BYTES = 64L * 1024
private val STREAM_CHECKPOINT_INTERVAL = 500.milliseconds
private const val MAX_CAUSE_DEPTH = 16

private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
