package com.comst19.dambom.feature.library.di

import androidx.media3.common.util.UnstableApi
import com.comst19.dambom.core.domain.repository.DeviceVideoExporter
import com.comst19.dambom.feature.library.api.InterruptedExportRecovery
import com.comst19.dambom.feature.library.compress.Media3VideoCompressor
import com.comst19.dambom.feature.library.compress.VideoCompressor
import com.comst19.dambom.feature.library.export.ExportCleanupNotifier
import com.comst19.dambom.feature.library.export.ExportDocumentStore
import com.comst19.dambom.feature.library.export.ToastExportCleanupNotifier
import com.comst19.dambom.feature.library.file.LibraryFileManager
import com.comst19.dambom.feature.library.subtitle.export.Media3SubtitleVideoExporter
import com.comst19.dambom.feature.library.subtitle.export.SubtitleVideoExporter
import com.comst19.dambom.feature.library.trim.export.ClipExporter
import com.comst19.dambom.feature.library.trim.export.VideoClipExporter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
@androidx.annotation.OptIn(UnstableApi::class)
internal interface ClipExportModule {
    @Binds
    fun bindVideoCompressor(implementation: Media3VideoCompressor): VideoCompressor

    @Binds
    fun bindSubtitleVideoExporter(implementation: Media3SubtitleVideoExporter): SubtitleVideoExporter

    @Binds
    fun bindClipExporter(implementation: VideoClipExporter): ClipExporter

    @Binds
    fun bindInterruptedExportRecovery(implementation: ExportDocumentStore): InterruptedExportRecovery

    @Binds
    fun bindExportCleanupNotifier(implementation: ToastExportCleanupNotifier): ExportCleanupNotifier

    @Binds
    fun bindDeviceVideoExporter(implementation: LibraryFileManager): DeviceVideoExporter
}
