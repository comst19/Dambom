package com.comst19.dambom.presentation

import com.comst19.dambom.core.common.ui.AppEvent
import com.comst19.dambom.core.common.ui.AppEventBus
import com.comst19.dambom.core.common.ui.SnackbarDuration
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.common.ui.locale.AppLanguagePreferences
import com.comst19.dambom.core.domain.model.AppSettings
import com.comst19.dambom.core.domain.model.DownloadRequest
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.model.DownloadStatusSnapshot
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.model.EnqueueDownloadsResult
import com.comst19.dambom.core.domain.model.LibrarySort
import com.comst19.dambom.core.domain.model.NetworkConnection
import com.comst19.dambom.core.domain.model.ThemeMode
import com.comst19.dambom.core.domain.repository.DownloadRepository
import com.comst19.dambom.core.domain.repository.NetworkMonitor
import com.comst19.dambom.core.domain.repository.SettingsRepository
import com.comst19.dambom.core.navigation.TopLevelNavKey
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.feature.home.api.HomeKey
import com.comst19.dambom.presentation.contract.AppStartupState
import com.comst19.dambom.presentation.contract.StartupFailure
import com.comst19.dambom.presentation.startup.StartupCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `startup stays initializing until coordinator completes then becomes ready`() =
        runTest(mainDispatcherRule.dispatcher) {
            val startupGate = CompletableDeferred<Unit>()
            val coordinator =
                object : StartupCoordinator {
                    override suspend fun initialize(): TopLevelNavKey {
                        startupGate.await()
                        return HomeKey
                    }
                }
            val viewModel =
                MainViewModel(
                    FakeSettingsRepository(),
                    FakeNetworkMonitor,
                    FakeDownloadRepository,
                    coordinator,
                    TrackingAppLanguagePreferences(),
                    AppEventBus(),
                )

            runCurrent()
            assertEquals(AppStartupState.Initializing, viewModel.startupState.value)

            startupGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(AppStartupState.Ready(HomeKey), viewModel.startupState.value)
        }

    @Test
    fun `startup failure clears the initializing state`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel =
                MainViewModel(
                    FakeSettingsRepository(),
                    FakeNetworkMonitor,
                    FakeDownloadRepository,
                    FailingStartupCoordinator,
                    TrackingAppLanguagePreferences(),
                    AppEventBus(),
                )

            advanceUntilIdle()

            assertEquals(AppStartupState.Failed(StartupFailure.InitializationFailed), viewModel.startupState.value)
        }

    @Test
    fun `download feedback ignores non actionable transitions and reports failures`() {
        val task = downloadTask(DownloadStatus.DOWNLOADING)

        assertEquals(
            null,
            downloadFailureFeedback(mapOf(task.id to DownloadStatus.QUEUED), listOf(task)),
        )
        assertEquals(
            null,
            downloadFailureFeedback(
                mapOf(task.id to DownloadStatus.DOWNLOADING),
                listOf(task.copy(status = DownloadStatus.COMPLETED)),
            ),
        )
        assertEquals(
            DownloadFailureFeedback(task.title),
            downloadFailureFeedback(
                mapOf(task.id to DownloadStatus.DOWNLOADING),
                listOf(task.copy(status = DownloadStatus.FAILED)),
            ),
        )
    }

    @Test
    fun `download feedback groups multiple failures`() {
        val first = downloadTask(DownloadStatus.FAILED).copy(id = "video-1", title = "영상 1")
        val second = downloadTask(DownloadStatus.FAILED).copy(id = "video-2", title = "영상 2")

        val feedback =
            checkNotNull(
                downloadFailureFeedback(
                    previousStatuses = mapOf(first.id to DownloadStatus.DOWNLOADING, second.id to DownloadStatus.DOWNLOADING),
                    tasks = listOf(first, second),
                ),
            )

        assertEquals(2, feedback.count)
        assertEquals(null, feedback.title)
    }

    @Test
    fun `download feedback excludes pending deletion failures`() {
        val pendingFailure = downloadTask(DownloadStatus.FAILED).copy(deletePending = true)

        val feedback =
            downloadFailureFeedback(
                previousStatuses = mapOf(pendingFailure.id to DownloadStatus.DOWNLOADING),
                tasks = listOf(pendingFailure),
            )

        assertEquals(null, feedback)
    }

    @Test
    fun `onAppResumed syncs system language and ensures pending downloads are scheduled`() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository = TrackingDownloadRepository()
            val languagePreferences = TrackingAppLanguagePreferences()
            val viewModel =
                MainViewModel(
                    FakeSettingsRepository(),
                    FakeNetworkMonitor,
                    repository,
                    SuccessfulStartupCoordinator,
                    languagePreferences,
                    AppEventBus(),
                )

            viewModel.onAppResumed()
            advanceUntilIdle()

            assertEquals(1, languagePreferences.syncCalls)
            assertEquals(1, repository.ensureScheduledCalls)
        }

    @Test
    fun `download failure transition emits snackbar event through app event bus`() =
        runTest(mainDispatcherRule.dispatcher) {
            val statuses = MutableStateFlow(listOf(downloadTask(DownloadStatus.DOWNLOADING)))
            val repository = StatusEmittingDownloadRepository(statuses)
            val eventBus = AppEventBus()
            var receivedEvent: AppEvent? = null
            val collector = launch { receivedEvent = eventBus.events.first() }

            MainViewModel(
                FakeSettingsRepository(),
                FakeNetworkMonitor,
                repository,
                SuccessfulStartupCoordinator,
                TrackingAppLanguagePreferences(),
                eventBus,
            )
            runCurrent()

            statuses.value = listOf(downloadTask(DownloadStatus.FAILED))
            advanceUntilIdle()
            collector.join()

            assertEquals(
                AppEvent.ShowSnackbar(
                    message = UiText.Resource(R.string.download_feedback_failed, listOf("여행 영상")),
                    duration = SnackbarDuration.Long,
                ),
                receivedEvent,
            )
        }
}

private object SuccessfulStartupCoordinator : StartupCoordinator {
    override suspend fun initialize(): TopLevelNavKey = HomeKey
}

private object FailingStartupCoordinator : StartupCoordinator {
    override suspend fun initialize(): TopLevelNavKey = error("Initialization failed")
}

private class TrackingAppLanguagePreferences : AppLanguagePreferences {
    var syncCalls = 0

    override suspend fun selectedLanguageTags(): String = ""

    override suspend fun apply(languageTag: String) = Unit

    override suspend fun syncSystemLanguage() {
        syncCalls++
    }
}

private class FakeSettingsRepository : SettingsRepository {
    override val settings: Flow<AppSettings> = flowOf(AppSettings())

    override suspend fun setPlaybackSpeed(speed: Float) = Unit

    override suspend fun setThemeMode(mode: ThemeMode) = Unit

    override suspend fun setClipboardSuggestion(
        promptShown: Boolean,
        enabled: Boolean,
    ) = Unit

    override suspend fun setSharedLinkAutoDownload(enabled: Boolean) = Unit

    override suspend fun setSharedLinkQuality(
        quality: com.comst19.dambom.core.domain.model.SharedLinkQuality,
        resolution: Int,
    ) = Unit

    override suspend fun setWifiOnlyDownloads(enabled: Boolean) = Unit

    override suspend fun setDownloadLocation(
        enabled: Boolean,
        treeUri: String?,
    ) = Unit

    override suspend fun setAutoExportCompletedDownloads(enabled: Boolean) = Unit

    override suspend fun setContinuousPlayback(enabled: Boolean) = Unit

    override suspend fun setLibrarySort(sort: LibrarySort) = Unit
}

private object FakeNetworkMonitor : NetworkMonitor {
    override val connection: Flow<NetworkConnection> = flowOf(NetworkConnection.UNMETERED)
}

private object FakeDownloadRepository : DownloadRepository {
    override val downloads: Flow<List<DownloadTask>> = flowOf(emptyList())

    override suspend fun setPrivate(
        ids: Set<String>,
        isPrivate: Boolean,
    ) = Unit

    override suspend fun enqueue(requests: List<DownloadRequest>) = EnqueueDownloadsResult(0, 0)

    override suspend fun pause(id: String) = Unit

    override suspend fun resume(id: String) = Unit

    override suspend fun cancel(id: String) = Unit

    override suspend fun toggleFavorite(id: String) = Unit

    override suspend fun rename(
        id: String,
        title: String,
    ) = Unit

    override suspend fun delete(id: String) = Unit

    override suspend fun retry(id: String) = Unit

    override suspend fun pauseAll() = Unit

    override suspend fun resumeAll() = Unit

    override suspend fun recoverPendingDownloads() = Unit

    override suspend fun refreshNetworkPolicy() = Unit
}

private class TrackingDownloadRepository : DownloadRepository by FakeDownloadRepository {
    var ensureScheduledCalls = 0

    override suspend fun ensurePendingDownloadsScheduled() {
        ensureScheduledCalls++
    }
}

private class StatusEmittingDownloadRepository(
    override val statuses: Flow<List<DownloadStatusSnapshot>>,
) : DownloadRepository by FakeDownloadRepository

private fun downloadTask(status: DownloadStatus) =
    DownloadStatusSnapshot(
        id = "video-1",
        title = "여행 영상",
        status = status,
    )
