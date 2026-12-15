package com.comst19.dambom.core.data.di

import com.comst19.dambom.core.data.download.AdaptiveDownloadWorkScheduler
import com.comst19.dambom.core.data.download.CompletedDownloadAutoExporter
import com.comst19.dambom.core.data.download.ContextDownloadWorkManager
import com.comst19.dambom.core.data.download.DownloadCompletionExporter
import com.comst19.dambom.core.data.download.DownloadWorkManager
import com.comst19.dambom.core.data.download.DownloadWorkScheduler
import com.comst19.dambom.core.data.download.JobSchedulerUidtBackend
import com.comst19.dambom.core.data.download.UidtJobBackend
import com.comst19.dambom.core.data.repository.ConnectivityNetworkMonitor
import com.comst19.dambom.core.data.repository.DefaultAppLanguagePreferenceStore
import com.comst19.dambom.core.data.repository.DefaultDownloadRepository
import com.comst19.dambom.core.data.repository.DefaultMediaDetectionRepository
import com.comst19.dambom.core.data.repository.DefaultPlaybackHistoryRepository
import com.comst19.dambom.core.data.repository.DefaultSettingsRepository
import com.comst19.dambom.core.data.repository.DefaultVideoTagRepository
import com.comst19.dambom.core.domain.repository.AppLanguagePreferenceStore
import com.comst19.dambom.core.domain.repository.DownloadRepository
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.core.domain.repository.NetworkMonitor
import com.comst19.dambom.core.domain.repository.PlaybackHistoryRepository
import com.comst19.dambom.core.domain.repository.SettingsRepository
import com.comst19.dambom.core.domain.repository.VideoTagRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
@Suppress("TooManyFunctions")
abstract class RepositoryModule {
    @Binds
    @Singleton
    abstract fun bindPlaybackHistory(implementation: DefaultPlaybackHistoryRepository): PlaybackHistoryRepository

    @Binds
    @Singleton
    abstract fun bindVideoTagRepository(implementation: DefaultVideoTagRepository): VideoTagRepository

    @Binds
    @Singleton
    abstract fun bindDownloadRepository(implementation: DefaultDownloadRepository): DownloadRepository

    @Binds
    @Singleton
    internal abstract fun bindMediaDetection(implementation: DefaultMediaDetectionRepository): MediaDetectionRepository

    @Binds
    @Singleton
    abstract fun bindSettingsRepository(implementation: DefaultSettingsRepository): SettingsRepository

    @Binds
    @Singleton
    abstract fun bindAppLanguagePreferenceStore(impl: DefaultAppLanguagePreferenceStore): AppLanguagePreferenceStore

    @Binds
    @Singleton
    internal abstract fun bindNetworkMonitor(implementation: ConnectivityNetworkMonitor): NetworkMonitor

    @Binds
    @Singleton
    internal abstract fun bindDownloadWorkManager(implementation: ContextDownloadWorkManager): DownloadWorkManager

    @Binds
    @Singleton
    internal abstract fun bindUidtJobBackend(implementation: JobSchedulerUidtBackend): UidtJobBackend

    @Binds
    @Singleton
    internal abstract fun bindDownloadWorkScheduler(scheduler: AdaptiveDownloadWorkScheduler): DownloadWorkScheduler

    @Binds
    @Singleton
    internal abstract fun bindAutoExporter(impl: CompletedDownloadAutoExporter): DownloadCompletionExporter
}
