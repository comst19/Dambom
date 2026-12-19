package com.comst19.dambom.feature.web

import androidx.lifecycle.SavedStateHandle
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.feature.web.contract.WebDetectionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WebProbeQueueTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `queued probes are bounded and released after a burst without hiding direct media`() =
        runTest(mainDispatcherRule.dispatcher) {
            val ready = CompletableDeferred<Unit>()
            var calls = 0
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String): MediaDetectionResult {
                        calls++
                        ready.await()
                        return MediaDetectionResult.Unsupported(UnsupportedReason.NO_MEDIA)
                    }
                }
            val viewModel = WebViewModel(repository, FakeNavigationDispatcher, SavedStateHandle())
            val id = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Page", 1L)
            repeat(512) { viewModel.onMediaRequest(id, 1L, "https://example.com/$it.m3u8") }
            runCurrent()
            assertEquals(2, calls)
            viewModel.onMediaRequest(id, 1L, "https://example.com/direct.mp4")
            runCurrent()
            assertEquals(
                WebDetectionState.Found(1),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
            ready.complete(Unit)
            advanceUntilIdle()
            assertEquals(128, calls)
            viewModel.onMediaRequest(id, 1L, "https://example.com/later.m3u8")
            advanceUntilIdle()
            assertEquals(129, calls)
        }

    @Test
    fun `a burst of unknown requests cannot crowd out a later HLS manifest`() =
        runTest(mainDispatcherRule.dispatcher) {
            val ready = CompletableDeferred<Unit>()
            val visited = mutableListOf<String>()
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String): MediaDetectionResult {
                        visited += url
                        ready.await()
                        return MediaDetectionResult.Unsupported(UnsupportedReason.NO_MEDIA)
                    }
                }
            val vm = WebViewModel(repository, FakeNavigationDispatcher, SavedStateHandle())
            val id = vm.uiState.value.currentTabId
            val manifest = "https://example.com/playlist.m3u8"
            vm.onPageStarted(id, FIRST_PAGE_URL, "Page", 1L)
            repeat(256) { vm.onMediaRequest(id, 1L, "https://example.com/resource/$it") }
            vm.onMediaRequest(id, 1L, manifest)
            runCurrent()
            assertEquals(2, visited.size)
            ready.complete(Unit)
            advanceUntilIdle()
            assertTrue(visited.size <= MAX_MEDIA_PROBES)
            assertTrue(manifest in visited)
        }

    @Test
    fun `unknown resource probe budget does not hide later video requests`() =
        runTest {
            val viewModel = createWebViewModel()
            val id = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Page", 1L)
            repeat(140) { viewModel.onMediaRequest(id, 1L, "https://example.com/api/$it") }
            advanceUntilIdle()
            viewModel.onMediaRequest(id, 1L, "https://example.com/video.mp4")
            advanceUntilIdle()
            assertEquals(
                WebDetectionState.Found(1),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }
}
