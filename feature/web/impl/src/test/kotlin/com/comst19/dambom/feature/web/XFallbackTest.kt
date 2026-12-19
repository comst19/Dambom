package com.comst19.dambom.feature.web

import androidx.lifecycle.SavedStateHandle
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.MediaResourceRequest
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.core.domain.repository.MediaDetectionSnapshots
import com.comst19.dambom.core.navigation.NavigationEvent
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.core.testing.SpyNavigationDispatcher
import com.comst19.dambom.feature.detection.api.DetectionResultKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class XFallbackTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `browser scans never perform a direct link lookup even in X fallback`() =
        runTest(mainDispatcherRule.dispatcher) {
            val scanned = mutableListOf<String>()
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String): MediaDetectionResult = error("Unexpected link lookup")

                    override suspend fun detectWebPage(url: String): MediaDetectionResult {
                        scanned += url
                        return FakeMediaDetectionRepository.detect(url)
                    }
                }
            for (autoOpen in listOf(false, true)) {
                val vm = WebViewModel(repository, SpyNavigationDispatcher(), SavedStateHandle())
                vm.applyInitialUrl(X_PAGE, autoOpenX = autoOpen)
                val id = vm.uiState.value.currentTabId
                vm.onPageStarted(id, X_PAGE, "Post", 1L)
                vm.onPageFinished(id, X_PAGE, "Post", 1L)
                runCurrent()
                vm.scanCurrentTab()
                runCurrent()
            }
            assertEquals(List(4) { X_PAGE }, scanned)
        }

    @Test
    fun `X fallback matches only original post media in either order and consumes navigation once`() =
        runTest(mainDispatcherRule.dispatcher) {
            for (domFirst in listOf(true, false)) {
                val saved = SavedStateHandle()
                val navigation = SpyNavigationDispatcher()
                val snapshots = MediaDetectionSnapshots()
                val vm = WebViewModel(FakeMediaDetectionRepository, navigation, saved, snapshots)
                vm.applyInitialUrl(X_PAGE, sharedLink = true, autoOpenX = true)
                val id = vm.uiState.value.currentTabId
                vm.onPageStarted(id, X_PAGE, "Post", 1L)
                vm.onMediaRequest(id, 1L, X_VIDEO.replace("/123/", "/987/"))
                vm.onPageFinished(id, X_PAGE, "Post", 1L)
                runCurrent()
                assertTrue(navigation.dispatched.isEmpty())
                val request = MediaResourceRequest(X_VIDEO, headers = mapOf("Referer" to X_PAGE), title = "Video")
                if (domFirst) vm.onXPostMedia(id, 1L, XPostMedia(setOf("x:123")))
                vm.onMediaRequest(id, 1L, request)
                runCurrent()
                if (!domFirst) {
                    assertTrue(navigation.dispatched.isEmpty())
                    vm.onXPostMedia(id, 1L, XPostMedia(setOf("x:123")))
                }
                vm.onXPostMedia(id, 1L, XPostMedia(setOf("x:123")))
                vm.onMediaRequest(id, 1L, X_VIDEO.replace("720", "360"))
                vm.openDetectedMedia()
                advanceUntilIdle()
                val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
                assertTrue(key.sharedLink)
                val snapshot = checkNotNull(snapshots.get(checkNotNull(key.snapshotId), key.url))
                assertEquals("Post", snapshot.pageTitle)
                assertEquals(directMediaResult(request, "Post").candidates, snapshot.candidates)

                val restored = WebViewModel(FakeMediaDetectionRepository, navigation, saved)
                restored.applyInitialUrl(X_PAGE, autoOpenX = true)
                restored.onPageStarted(id, X_PAGE, "Post", 2L)
                restored.onXPostMedia(id, 2L, XPostMedia(setOf("x:123")))
                restored.onMediaRequest(id, 2L, X_VIDEO)
                runCurrent()
                assertEquals(1, navigation.dispatched.size)
                restored.openDetectedMedia()
                runCurrent()
                assertEquals(2, navigation.dispatched.size)
            }
        }

    @Test
    fun `X page scan keeps variants and excludes other resources after canonical redirect`() =
        runTest(mainDispatcherRule.dispatcher) {
            val repo = ControllableMediaDetectionRepository()
            val snapshots = MediaDetectionSnapshots()
            val navigation = SpyNavigationDispatcher()
            val vm = WebViewModel(repo, navigation, SavedStateHandle(), snapshots)
            vm.applyInitialUrl("https://twitter.com/i/status/42?s=20", autoOpenX = true)
            val id = vm.uiState.value.currentTabId
            vm.onPageStarted(id, X_PAGE, "Web", 1L)
            vm.onMediaRequest(id, 1L, "https://example.com/unrelated.mp4")
            vm.onPageFinished(id, X_PAGE, "Web", 1L)
            val video = directMediaResult(MediaResourceRequest(X_VIDEO), "Title").candidates.single()
            val candidate = video.copy(variants = video.downloadVariants)
            val success = MediaDetectionResult.Success("Author", listOf(candidate), true)
            repo.complete(success)
            advanceUntilIdle()
            vm.onXPostMedia(id, 1L, XPostMedia(setOf("x:123")))
            runCurrent()
            val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
            assertEquals(X_PAGE, key.url)
            assertEquals(success, snapshots.get(checkNotNull(key.snapshotId), key.url))
        }

    @Test
    fun `login dialog blocks successful rescan and paused browser waits for resume`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val repo = ControllableMediaDetectionRepository()
            val vm = WebViewModel(repo, navigation, SavedStateHandle())
            vm.applyInitialUrl(X_PAGE, autoOpenX = true)
            vm.onPageStarted(1L, X_PAGE, "Post", 1L)
            vm.onXPostMedia(1L, 1L, XPostMedia(blocked = true))
            vm.onPageFinished(1L, X_PAGE, "Post", 1L)
            repo.complete(directMediaResult(MediaResourceRequest(X_VIDEO), "Post"))
            advanceUntilIdle()
            assertTrue(navigation.dispatched.isEmpty())
            vm.onWebPaused()
            vm.onXPostMedia(1L, 1L, XPostMedia(setOf("x:123")))
            advanceUntilIdle()
            assertTrue(navigation.dispatched.isEmpty())
            vm.onWebResumed()
            advanceUntilIdle()
            assertEquals(1, navigation.dispatched.size)
            vm.onWebPaused()
            vm.onWebResumed()
            vm.onMediaRequest(1L, 1L, X_VIDEO)
            vm.onXPostMedia(1L, 1L, XPostMedia(setOf("x:123")))
            advanceUntilIdle()
            assertEquals(1, navigation.dispatched.size)
            vm.openDetectedMedia()
            advanceUntilIdle()
            assertEquals(2, navigation.dispatched.size)
        }

    @Test
    fun `manual browsing login navigation and stale or background X results do not redirect`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            for (page in listOf(X_PAGE, FIRST_PAGE_URL, "https://x.com/i/flow/login", "https://x.com/u/status/43")) {
                val vm = WebViewModel(FakeMediaDetectionRepository, navigation, SavedStateHandle())
                vm.applyInitialUrl(X_PAGE, autoOpenX = page != X_PAGE)
                vm.onPageStarted(1L, page, "Page", 1L)
                vm.onPageStarted(1L, X_PAGE, "Returned", 2L)
                vm.onXPostMedia(1L, 2L, XPostMedia(setOf("x:123")))
                vm.onMediaRequest(1L, 2L, X_VIDEO)
                advanceUntilIdle()
            }
            val vm = WebViewModel(FakeMediaDetectionRepository, navigation, SavedStateHandle())
            vm.applyInitialUrl(X_PAGE, autoOpenX = true)
            vm.onPageStarted(1L, X_PAGE, "Post", 3L)
            vm.onXPostMedia(1L, 2L, XPostMedia(setOf("x:123")))
            vm.onMediaRequest(1L, 3L, X_VIDEO)
            runCurrent()
            vm.createTab(SECOND_PAGE_URL)
            vm.onXPostMedia(1L, 3L, XPostMedia(setOf("x:123")))
            advanceUntilIdle()
            assertTrue(navigation.dispatched.isEmpty())
        }
}

private const val X_PAGE = "https://x.com/user/status/42"
private const val X_VIDEO = "https://video.twimg.com/ext_tw_video/123/vid/720/video.mp4?tag=1"
