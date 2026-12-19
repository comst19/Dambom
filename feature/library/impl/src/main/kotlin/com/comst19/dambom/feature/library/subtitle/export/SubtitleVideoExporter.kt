package com.comst19.dambom.feature.library.subtitle.export

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import com.comst19.dambom.feature.library.export.VideoExportFiles
import com.comst19.dambom.feature.library.export.transformVideo
import com.comst19.dambom.feature.library.subtitle.model.SubtitleCue
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

internal interface SubtitleVideoExporter {
    suspend fun export(
        path: String,
        cues: List<SubtitleCue>,
        destination: String,
        onProgress: (Int?) -> Unit,
    )

    suspend fun discard(destination: String)
}

@UnstableApi
internal class Media3SubtitleVideoExporter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val files: VideoExportFiles,
    ) : SubtitleVideoExporter {
        override suspend fun export(
            path: String,
            cues: List<SubtitleCue>,
            destination: String,
            onProgress: (Int?) -> Unit,
        ) {
            files.save(destination) { output ->
                require(cues.isNotEmpty())
                transformVideo(context, output, onProgress) {
                    EditedMediaItem
                        .Builder(MediaItem.fromUri(path))
                        .setEffects(Effects(emptyList(), listOf(OverlayEffect(listOf(SubtitleBitmapOverlay(cues))))))
                        .build()
                }
            }
        }

        override suspend fun discard(destination: String) = files.discard(destination)
    }
