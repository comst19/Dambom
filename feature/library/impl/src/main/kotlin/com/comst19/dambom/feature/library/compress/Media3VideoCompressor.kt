package com.comst19.dambom.feature.library.compress

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.VideoEncoderSettings
import com.comst19.dambom.core.coroutine.IoDispatcher
import com.comst19.dambom.feature.library.export.VideoExportFiles
import com.comst19.dambom.feature.library.export.transformVideo
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@UnstableApi
internal class Media3VideoCompressor
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        private val files: VideoExportFiles,
    ) : VideoCompressor {
        override suspend fun inspect(path: String): CompressionSource =
            withContext(ioDispatcher) {
                val file = File(path)
                check(file.isFile && file.length() > 0L)
                val reader = MediaMetadataRetriever()
                try {
                    reader.setDataSource(path)
                    val width =
                        checkNotNull(
                            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull(),
                        )
                    val height =
                        checkNotNull(
                            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull(),
                        )
                    val duration =
                        checkNotNull(
                            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull(),
                        )
                    check(width >= 2 && height >= 2 && duration > 0L)
                    val rotated =
                        (
                            reader
                                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                                ?.toIntOrNull() ?: 0
                        ) % HALF_TURN_DEGREES != 0
                    val bitrate =
                        reader
                            .extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                            ?.toIntOrNull()
                            ?.takeIf { it > 0 }
                            ?: (file.length().toDouble() * BITS_PER_BYTE_MILLIS / duration)
                                .coerceIn(1.0, Int.MAX_VALUE.toDouble())
                                .toInt()
                    CompressionSource(
                        width = if (rotated) height else width,
                        height = if (rotated) width else height,
                        durationMillis = duration,
                        bytes = file.length(),
                        bitrate = bitrate,
                    )
                } finally {
                    reader.release()
                }
            }

        override suspend fun compress(
            path: String,
            profile: CompressionProfile,
            destination: String,
            onProgress: (Int?) -> Unit,
        ): Long =
            files.save(destination) { output ->
                val source = inspect(path)
                val settings = source.settings(profile)
                transformVideo(context, output, onProgress) { builder ->
                    builder.setEncoderFactory(compressionEncoder(settings))
                    EditedMediaItem
                        .Builder(MediaItem.fromUri(Uri.fromFile(File(path))))
                        .setEffects(
                            Effects(
                                emptyList(),
                                listOf(
                                    Presentation.createForWidthAndHeight(
                                        settings.width,
                                        settings.height,
                                        Presentation.LAYOUT_SCALE_TO_FIT,
                                    ),
                                ),
                            ),
                        ).build()
                }
                withContext(ioDispatcher) {
                    if (output.length() >= source.bytes) {
                        throw CompressionNotSmallerException(
                            "Input=${source.bytes}, output=${output.length()}, settings=$settings",
                        )
                    }
                }
                onProgress(null)
            }

        override suspend fun discard(destination: String) = files.discard(destination)

        private fun compressionEncoder(settings: CompressionSettings): DefaultEncoderFactory =
            DefaultEncoderFactory
                .Builder(context)
                .setRequestedVideoEncoderSettings(
                    VideoEncoderSettings
                        .Builder()
                        .setBitrate(settings.videoBitrate)
                        .setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                        .build(),
                ).setRequestedAudioEncoderSettings(
                    AudioEncoderSettings.Builder().setBitrate(COMPRESSION_AUDIO_BITRATE).build(),
                ).build()
    }

private const val HALF_TURN_DEGREES = 180
