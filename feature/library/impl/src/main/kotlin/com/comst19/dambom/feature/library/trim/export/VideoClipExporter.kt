package com.comst19.dambom.feature.library.trim.export

import android.content.Context
import android.media.MediaMetadataRetriever
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EditedMediaItem
import com.comst19.dambom.core.coroutine.IoDispatcher
import com.comst19.dambom.feature.library.export.VideoExportFiles
import com.comst19.dambom.feature.library.export.transformVideo
import com.comst19.dambom.feature.library.trim.contract.TrimSelection
import com.comst19.dambom.feature.library.trim.media.clippedMediaItem
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

@UnstableApi
internal class VideoClipExporter
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        private val files: VideoExportFiles,
    ) : ClipExporter {
        override suspend fun durationMillis(path: String): Long =
            withContext(ioDispatcher) {
                check(File(path).isFile)
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(path)
                    val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    checkNotNull(duration?.toLongOrNull()).also { check(it > 0L) }
                } finally {
                    retriever.release()
                }
            }

        override suspend fun export(
            path: String,
            selection: TrimSelection,
            destination: String,
            onProgress: (Int?) -> Unit,
        ) {
            files.save(destination) { output ->
                require(selection.isValidFor(durationMillis(path)))
                transformVideo(context, output, onProgress) {
                    EditedMediaItem.Builder(clippedMediaItem(path, selection)).build()
                }
                onProgress(null)
            }
        }

        override suspend fun discard(destination: String) = files.discard(destination)
    }
