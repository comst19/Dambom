package com.comst19.dambom.feature.library.export

import android.content.Context
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.FrameworkMuxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.comst19.dambom.core.common.util.VideoExportGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@UnstableApi
internal suspend fun transformVideo(
    context: Context,
    output: File,
    onProgress: (Int?) -> Unit,
    configure: Transformer.Builder.() -> EditedMediaItem,
) = VideoExportGate.shared.run {
    withContext(Dispatchers.Main.immediate) {
        val completed = CompletableDeferred<Unit>()
        val builder =
            Transformer
                .Builder(context)
                .setMuxerFactory(FrameworkMuxer.Factory())
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(
                    object : Transformer.Listener {
                        override fun onCompleted(
                            composition: Composition,
                            exportResult: ExportResult,
                        ) {
                            completed.complete(Unit)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            completed.completeExceptionally(exportException)
                        }
                    },
                )
        val item = builder.configure()
        val transformer = builder.build()
        val progress =
            launch {
                val holder = ProgressHolder()
                while (true) {
                    delay(PROGRESS_INTERVAL_MILLIS)
                    val state = transformer.getProgress(holder)
                    onProgress(if (state == Transformer.PROGRESS_STATE_AVAILABLE) holder.progress else null)
                }
            }
        try {
            transformer.start(item, output.absolutePath)
            completed.await()
        } finally {
            progress.cancel()
            transformer.cancel()
        }
    }
}

private const val PROGRESS_INTERVAL_MILLIS = 300L
