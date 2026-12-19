package com.comst19.dambom.feature.downloads

import androidx.lifecycle.SavedStateHandle
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import app.cash.turbine.test
import com.comst19.dambom.core.common.ui.AppEvent
import com.comst19.dambom.core.common.ui.AppEventBus
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.domain.model.DownloadRequest
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.model.EnqueueDownloadsResult
import com.comst19.dambom.core.domain.repository.DownloadRepository
import com.comst19.dambom.core.navigation.NavigationState
import com.comst19.dambom.core.navigation.Navigator
import com.comst19.dambom.core.navigation.TopLevelBackBehavior
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.core.testing.SpyNavigationDispatcher
import com.comst19.dambom.feature.downloads.api.DownloadsKey
import com.comst19.dambom.feature.downloads.component.thumbnailSource
import com.comst19.dambom.feature.downloads.contract.DownloadsSnapshot
import com.comst19.dambom.feature.downloads.contract.DownloadsViewMode
import com.comst19.dambom.feature.home.api.HomeKey
import com.comst19.dambom.feature.library.api.LibraryKey
import com.comst19.dambom.feature.library.api.VideoDetailKey
import com.comst19.dambom.feature.web.api.WebKey
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadsUiStateTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `opening library finishes the download flow and both back and home return to home`() =
        runTest(mainDispatcherRule.dispatcher) {
            listOf(false, true).forEach { fromWeb ->
                listOf(false, true).forEach { useBack ->
                    val homeStack = NavBackStack<NavKey>(HomeKey)
                    if (fromWeb) homeStack.add(WebKey("https://example.com"))
                    homeStack.add(DownloadsKey)
                    val state =
                        NavigationState(
                            bottomHomeKey = HomeKey,
                            bottomBarKeys = setOf(HomeKey, LibraryKey),
                            topLevelHistory = NavBackStack<NavKey>(HomeKey),
                            backStacks =
                                mapOf(
                                    HomeKey to homeStack,
                                    LibraryKey to NavBackStack<NavKey>(LibraryKey, VideoDetailKey("previous")),
                                ),
                            topLevelBackBehavior = TopLevelBackBehavior.ExitThroughHome,
                        )
                    val navigation = SpyNavigationDispatcher()
                    val navigator = Navigator(state)
                    val viewModel =
                        DownloadsViewModel(
                            EmptyDownloadRepository,
                            navigation,
                            SavedStateHandle(),
                            AppEventBus(),
                            defaultDispatcher = mainDispatcherRule.dispatcher,
                        )

                    viewModel.openLibrary()
                    advanceUntilIdle()
                    navigation.dispatched.forEach(navigator::handle)

                    assertEquals(LibraryKey, state.currentKey)
                    assertEquals(listOf(HomeKey), homeStack.toList())
                    assertEquals(listOf(LibraryKey), state.currentStack.toList())

                    if (useBack) navigator.goBack() else navigator.navigateTopLevel(HomeKey)

                    assertEquals(HomeKey, state.currentKey)
                    assertTrue(state.isAtRoot)
                }
            }
        }

    @Test
    fun `summary counts active queue and weighted progress`() {
        val state =
            DownloadsSnapshot(
                tasks =
                    persistentListOf(
                        downloadTestTask("active", DownloadStatus.DOWNLOADING, 50L, 100L),
                        downloadTestTask("queued", DownloadStatus.QUEUED, 0L, 100L),
                        downloadTestTask("done", DownloadStatus.COMPLETED, 100L, 100L),
                    ),
            )

        assertEquals(1, state.activeCount)
        assertEquals(3, state.totalCount)
        assertEquals(0.5f, state.progress)
        assertTrue(state.canPauseAll)
    }

    @Test
    fun `summary progress excludes bytes with unknown expected size`() {
        val state =
            DownloadsSnapshot(
                tasks =
                    persistentListOf(
                        downloadTestTask("known", DownloadStatus.DOWNLOADING, 25L, 100L),
                        downloadTestTask("unknown", DownloadStatus.DOWNLOADING, 1_000L, null),
                    ),
            )

        assertEquals(0.25f, state.progress)
    }

    @Test
    fun `snapshot groups preserve task order and update when copied`() {
        val first = downloadTestTask("first", DownloadStatus.QUEUED, 25L, 100L)
        val second = downloadTestTask("second", DownloadStatus.QUEUED, 0L, null)
        val failed = downloadTestTask("failed", DownloadStatus.FAILED, 100L, 100L)
        val state = DownloadsSnapshot(tasks = persistentListOf(first, failed, second))

        assertEquals(listOf(first, second), state.tasksByStatus[DownloadStatus.QUEUED])
        assertEquals(listOf(failed), state.tasksByStatus[DownloadStatus.FAILED])
        assertEquals(0.25f, state.progress)

        val paused = state.copy(tasks = persistentListOf(first.copy(status = DownloadStatus.PAUSED)))
        assertEquals(false, paused.canPauseAll)
        assertTrue(paused.canResumeAll)
        assertNull(paused.tasksByStatus[DownloadStatus.QUEUED])
        assertEquals(1, paused.tasksByStatus[DownloadStatus.PAUSED]?.size)
    }

    @Test
    fun `completed downloads disappear from the downloads screen`() {
        val downloading = downloadTestTask("downloading", DownloadStatus.DOWNLOADING, 50L, 100L)
        val paused = downloadTestTask("paused", DownloadStatus.PAUSED, 25L, 100L)

        val state =
            toDownloadsSnapshot(
                tasks =
                    listOf(
                        downloadTestTask("completed", DownloadStatus.COMPLETED, 100L, 100L),
                        downloading,
                        paused,
                    ),
                pending = emptyList(),
            )

        assertEquals(listOf(downloading, paused), state.tasks)
        assertEquals(2, state.totalCount)
    }

    @Test
    fun `only non completed pending deletion uses the retry cleanup section`() {
        val normal = downloadTestTask("normal", DownloadStatus.DOWNLOADING, 50L, 100L)
        val completedPending =
            downloadTestTask("completed-pending", DownloadStatus.COMPLETED, 100L, 100L).copy(deletePending = true)
        val activePending =
            downloadTestTask("active-pending", DownloadStatus.DOWNLOADING, 50L, 100L).copy(deletePending = true)

        val state =
            toDownloadsSnapshot(
                tasks = listOf(normal, completedPending, activePending),
                pending = listOf(completedPending, activePending),
            )

        assertEquals(listOf(normal), state.tasksByStatus[DownloadStatus.DOWNLOADING])
        assertEquals(listOf(activePending), state.pendingDeletionTasks)
        assertEquals(1, state.activeCount)
        assertEquals(1, state.totalCount)
        assertTrue(state.canPauseAll)
    }

    @Test
    fun `overlapping repository flows show a pending deletion once`() =
        runTest(mainDispatcherRule.dispatcher) {
            val normal = downloadTestTask("normal", DownloadStatus.DOWNLOADING, 50L, 100L)
            val pending =
                downloadTestTask("pending", DownloadStatus.DOWNLOADING, 50L, 100L).copy(deletePending = true)
            val repository =
                object : DownloadRepository by EmptyDownloadRepository {
                    override val downloads = flowOf(listOf(normal, pending))
                    override val deletionPendingDownloads = flowOf(listOf(pending))
                }
            val viewModel =
                DownloadsViewModel(
                    repository,
                    SpyNavigationDispatcher(),
                    SavedStateHandle(),
                    AppEventBus(),
                    defaultDispatcher = mainDispatcherRule.dispatcher,
                )

            viewModel.uiState.test {
                awaitItem()
                val initial = awaitItem()
                assertEquals(DownloadsViewMode.GRID, initial.viewMode)
                val state = initial.queue

                assertEquals(listOf(normal), state.tasksByStatus[DownloadStatus.DOWNLOADING])
                assertEquals(listOf(pending), state.pendingDeletionTasks)
                viewModel.setViewMode(DownloadsViewMode.LIST)
                val listState = awaitItem()
                assertEquals(DownloadsViewMode.LIST, listState.viewMode)
                assertSame(state, listState.queue)
            }
        }

    @Test
    fun `view mode restores from saved state`() {
        val savedStateHandle = SavedStateHandle()
        DownloadsViewModel(
            EmptyDownloadRepository,
            SpyNavigationDispatcher(),
            savedStateHandle,
            AppEventBus(),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        ).setViewMode(DownloadsViewMode.LIST)

        val restored =
            DownloadsViewModel(
                EmptyDownloadRepository,
                SpyNavigationDispatcher(),
                savedStateHandle,
                AppEventBus(),
                defaultDispatcher = mainDispatcherRule.dispatcher,
            )

        assertEquals(DownloadsViewMode.LIST, restored.uiState.value.viewMode)
    }

    @Test
    fun `thumbnails load only from completed local files`() {
        assertNull(downloadTestTask("paused", DownloadStatus.PAUSED, 0L, 100L).thumbnailSource())
        assertNull(downloadTestTask("downloading", DownloadStatus.DOWNLOADING, 50L, 100L).thumbnailSource())
        assertEquals(
            "/videos/completed.mp4",
            downloadTestTask(
                id = "completed",
                status = DownloadStatus.COMPLETED,
                downloadedBytes = 100L,
                expectedBytes = 100L,
                localFilePath = "/videos/completed.mp4",
            ).thumbnailSource(),
        )
    }

    @Test
    fun `repository command failure is reported without crashing`() =
        runTest(mainDispatcherRule.dispatcher) {
            val events = AppEventBus()
            val viewModel =
                DownloadsViewModel(
                    FailingDownloadRepository,
                    SpyNavigationDispatcher(),
                    SavedStateHandle(),
                    events,
                    defaultDispatcher = mainDispatcherRule.dispatcher,
                )

            viewModel.pause("video")
            advanceUntilIdle()

            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.downloads_command_failed)),
                events.events.first(),
            )
        }
}

private object EmptyDownloadRepository : DownloadRepository {
    override val downloads: Flow<List<DownloadTask>> = flowOf(emptyList())

    override suspend fun setPrivate(
        ids: Set<String>,
        isPrivate: Boolean,
    ) = Unit

    override suspend fun enqueue(requests: List<DownloadRequest>): EnqueueDownloadsResult =
        EnqueueDownloadsResult(addedCount = 0, duplicateCount = 0)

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

private object FailingDownloadRepository : DownloadRepository by EmptyDownloadRepository {
    override suspend fun pause(id: String): Unit = error("database unavailable")
}

internal fun downloadTestTask(
    id: String,
    status: DownloadStatus,
    downloadedBytes: Long,
    expectedBytes: Long?,
    localFilePath: String? = null,
) = DownloadTask(
    id = id,
    url = "https://example.com/$id.mp4",
    sourcePageUrl = "https://example.com",
    title = id,
    mimeType = "video/mp4",
    expectedBytes = expectedBytes,
    downloadedBytes = downloadedBytes,
    quality = "원본",
    status = status,
    failureReason = null,
    localFileName = null,
    localFilePath = localFilePath,
    createdAtMillis = 1L,
    updatedAtMillis = 1L,
)
