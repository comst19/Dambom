package com.comst19.dambom.feature.library

import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.comst19.dambom.core.common.ui.AppEvent
import com.comst19.dambom.core.common.ui.AppEventBus
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.domain.model.AppSettings
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.model.LibrarySort
import com.comst19.dambom.core.domain.model.PrivateVideoSession
import com.comst19.dambom.core.domain.repository.SettingsRepository
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.core.testing.SpyNavigationDispatcher
import com.comst19.dambom.feature.library.export.ExportDocumentStore
import com.comst19.dambom.feature.library.file.LibraryFileManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class LibrarySortTest {
    @get:Rule val dispatcherRule = MainDispatcherRule()

    private val small = libraryTestVideo("/small.mp4").copy(id = "small", downloadedBytes = 1L, createdAtMillis = 2L)
    private val large = libraryTestVideo("/large.mp4").copy(id = "large", downloadedBytes = 9L, createdAtMillis = 1L)

    @Test
    fun `chosen sort reorders the list and is shared by a new view model`() =
        runTest(dispatcherRule.dispatcher) {
            val settings = SortSettings()
            val viewModel = viewModel(settings)
            backgroundScope.launch { viewModel.uiState.collect {} }
            runCurrent()
            assertEquals(listOf("small", "large"), viewModel.videoIds())

            viewModel.setSort(LibrarySort.LARGEST)
            runCurrent()
            assertEquals(listOf("large", "small"), viewModel.videoIds())

            val reopened = viewModel(settings)
            backgroundScope.launch { reopened.uiState.collect {} }
            runCurrent()
            assertEquals(LibrarySort.LARGEST, reopened.uiState.value.sort)
            assertEquals(listOf("large", "small"), reopened.videoIds())
        }

    @Test
    fun `watched filter updates when only the playback position reaches the end`() =
        runTest(dispatcherRule.dispatcher) {
            val history = LibraryTestPlaybackHistory()
            history.saveProgress("small", positionMillis = 10L, durationMillis = 100L, lastPlayedAtMillis = 5L)
            val viewModel = viewModel(SortSettings(), history)
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.setWatchedOnly(true)
            runCurrent()
            assertEquals(emptyList<String>(), viewModel.videoIds())

            history.saveProgress("small", positionMillis = 100L, durationMillis = 100L, lastPlayedAtMillis = 5L)
            runCurrent()
            assertEquals(listOf("small"), viewModel.videoIds())
        }

    @Test
    fun `failed sort persistence reports error and keeps the current order`() =
        runTest(dispatcherRule.dispatcher) {
            val events = AppEventBus()
            val viewModel = viewModel(SortSettings(failWrites = true), events = events)
            backgroundScope.launch { viewModel.uiState.collect {} }
            viewModel.setSort(LibrarySort.LARGEST)
            runCurrent()

            assertEquals(listOf("small", "large"), viewModel.videoIds())
            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.library_sort_failure, emptyList())),
                events.events.first(),
            )
        }

    private fun LibraryViewModel.videoIds() = uiState.value.videos.map(DownloadTask::id)

    private fun viewModel(
        settings: SettingsRepository,
        history: LibraryTestPlaybackHistory = LibraryTestPlaybackHistory(),
        events: AppEventBus = AppEventBus(),
    ) = LibraryViewModel(
        LibraryTestDownloads(listOf(small, large)),
        settings,
        SpyNavigationDispatcher(),
        SavedStateHandle(),
        LibraryFileManager(
            ApplicationProvider.getApplicationContext(),
            dispatcherRule.dispatcher,
            ExportDocumentStore(ApplicationProvider.getApplicationContext(), dispatcherRule.dispatcher),
        ),
        events,
        history,
        privateVideoSession = PrivateVideoSession(),
        defaultDispatcher = dispatcherRule.dispatcher,
    )
}

private class SortSettings(
    private val failWrites: Boolean = false,
) : SettingsRepository by LibraryTestSettings {
    override val settings = MutableStateFlow(AppSettings())

    override suspend fun setLibrarySort(sort: LibrarySort) {
        if (failWrites) throw IOException("write failed")
        settings.value = settings.value.copy(librarySort = sort)
    }
}
