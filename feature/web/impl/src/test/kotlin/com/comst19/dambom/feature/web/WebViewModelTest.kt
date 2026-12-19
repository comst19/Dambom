package com.comst19.dambom.feature.web

import androidx.lifecycle.SavedStateHandle
import com.comst19.dambom.core.domain.model.InlineHls
import com.comst19.dambom.core.domain.model.MediaCandidate
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.MediaResourceRequest
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.core.domain.repository.MediaDetectionSnapshots
import com.comst19.dambom.core.navigation.NavigationDispatcher
import com.comst19.dambom.core.navigation.NavigationEvent
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.core.testing.SpyNavigationDispatcher
import com.comst19.dambom.feature.detection.api.DetectionResultKey
import com.comst19.dambom.feature.web.contract.MAX_WEB_TABS
import com.comst19.dambom.feature.web.contract.RecentPage
import com.comst19.dambom.feature.web.contract.WebDetectionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class XFallbackTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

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
}

@OptIn(ExperimentalCoroutinesApi::class)
class WebViewModelTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `mixed page preserves clear downloads and the exclusion notice`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val snapshots = MediaDetectionSnapshots()
            val viewModel = WebViewModel(FakeMediaDetectionRepository, navigation, SavedStateHandle(), snapshots)
            val id = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Mixed", 1L)
            viewModel.onMediaRequest(id, 1L, "https://example.com/clear.mp4")
            viewModel.onMediaRequest(id, 1L, "https://example.com/protected.mp4")
            val protected = MediaResourceRequest("https://example.com/protected.mp4", isProtected = true)
            viewModel.onMediaRequest(id, 1L, protected)
            viewModel.onMediaRequest(id, 1L, "https://example.com/protected.mp4")
            advanceUntilIdle()
            assertEquals(
                WebDetectionState.Found(1, true),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
            viewModel.openDetectedMedia()
            advanceUntilIdle()
            val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
            val snapshot = snapshots.get(checkNotNull(key.snapshotId), key.url)
            assertEquals(true, snapshot?.hasProtectedMedia)
            assertEquals("https://example.com/clear.mp4", snapshot?.candidates?.single()?.url)
        }

    @Test
    fun `blob protection signal does not discard a separate clear video`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = createViewModel()
            val id = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Mixed", 1L)
            viewModel.onMediaRequest(id, 1L, MediaResourceRequest(FIRST_PAGE_URL, isProtected = true))
            viewModel.onMediaRequest(id, 1L, "https://example.com/clear.mp4")
            advanceUntilIdle()
            assertEquals(
                WebDetectionState.Found(1, true),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }

    @Test
    fun `protected source is removed and cannot return through late metadata or rescan`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val viewModel = WebViewModel(FakeMediaDetectionRepository, navigation, SavedStateHandle())
            val id = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Page", 1L)
            viewModel.onMediaRequest(id, 1L, "https://example.com/video.mp4")
            advanceUntilIdle()
            assertEquals(
                WebDetectionState.Found(1),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
            viewModel.onMediaRequest(id, 1L, MediaResourceRequest("https://example.com/video.mp4", isProtected = true))
            viewModel.onMediaRequest(id, 1L, "https://example.com/video.mp4")
            viewModel.scanCurrentTab()
            viewModel.openDetectedMedia()
            advanceUntilIdle()
            assertEquals(
                WebDetectionState.NotFound(UnsupportedReason.DRM_PROTECTED),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
            assertTrue(navigation.dispatched.isEmpty())
            viewModel.onPageStarted(id, SECOND_PAGE_URL, "Other", 2L)
            viewModel.onMediaRequest(id, 1L, MediaResourceRequest(FIRST_PAGE_URL, isProtected = true))
            viewModel.onMediaRequest(id, 2L, "https://example.com/clear.mp4")
            advanceUntilIdle()
            assertEquals(
                WebDetectionState.Found(1),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }

    @Test
    fun `YouTube page warns before playback and cannot collect preview or ad files`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = createViewModel()
            val id = viewModel.uiState.value.currentTabId
            val url = "https://m.youtube.com/watch?v=123"
            viewModel.onPageStarted(id, url, "YouTube", 1L)
            viewModel.onPageFinished(id, url, "YouTube", 1L)
            viewModel.onMediaRequest(id, 1L, "https://example.com/ad.mp4")
            viewModel.scanCurrentTab()
            advanceUntilIdle()
            assertEquals(
                WebDetectionState.NotFound(UnsupportedReason.UNSUPPORTED_SERVICE),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }

    @Test
    fun `DRM manifest probe is shown without requiring a manual rescan`() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String): MediaDetectionResult =
                        MediaDetectionResult.Unsupported(UnsupportedReason.DRM_PROTECTED)
                }
            val viewModel = WebViewModel(repository, FakeNavigationDispatcher, SavedStateHandle())
            val id = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Page", 1L)
            viewModel.onMediaRequest(id, 1L, "https://example.com/protected.mpd")
            advanceUntilIdle()
            assertEquals(
                WebDetectionState.NotFound(UnsupportedReason.DRM_PROTECTED),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }

    @Test
    fun `automatic result belongs to its original tab and is cancelled on navigation`() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository = ControllableMediaDetectionRepository()
            val viewModel = WebViewModel(repository, FakeNavigationDispatcher, SavedStateHandle())
            val firstTab = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(firstTab, FIRST_PAGE_URL, "First", 1L)
            viewModel.onPageFinished(firstTab, FIRST_PAGE_URL, "First", 1L)
            runCurrent()
            viewModel.createTab(SECOND_PAGE_URL)
            val secondTab = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(secondTab, SECOND_PAGE_URL, "Second", 2L)
            viewModel.onPageFinished(secondTab, SECOND_PAGE_URL, "Second", 2L)
            runCurrent()
            viewModel.updatePage(secondTab, "https://example.com/third", "Third")
            repository.complete(
                MediaDetectionResult.Success(
                    "First",
                    listOf(MediaCandidate("video", "https://example.com/video.mp4", "Video", "video/mp4", null)),
                ),
            )
            advanceUntilIdle()
            assertEquals(
                WebDetectionState.Found(1),
                viewModel.uiState.value.tabs
                    .first { it.id == firstTab }
                    .detectionState,
            )
            assertEquals(
                WebDetectionState.Idle,
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }

    @Test
    fun `page finish automatically scans once without playback and refreshes on reload`() =
        runTest(mainDispatcherRule.dispatcher) {
            val calls = mutableListOf<String>()
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String): MediaDetectionResult {
                        calls.add(url)
                        return MediaDetectionResult.Success(
                            "Page",
                            listOf(
                                MediaCandidate("video", "https://example.com/video.mp4", "Video", "video/mp4", null),
                            ),
                        )
                    }
                }
            val viewModel = WebViewModel(repository, FakeNavigationDispatcher, SavedStateHandle())
            val id = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Page", 1L)
            viewModel.onPageFinished(id, FIRST_PAGE_URL, "Page", 1L)
            viewModel.onPageFinished(id, FIRST_PAGE_URL, "Page", 1L)
            advanceUntilIdle()
            assertEquals(listOf(FIRST_PAGE_URL), calls)
            assertEquals(
                WebDetectionState.Found(1),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )

            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Page", 2L)
            val reloading = checkNotNull(viewModel.uiState.value.currentTab)
            assertEquals(WebDetectionState.Idle, reloading.detectionState)
            viewModel.onPageFinished(id, FIRST_PAGE_URL, "Page", 2L)
            advanceUntilIdle()
            assertEquals(listOf(FIRST_PAGE_URL, FIRST_PAGE_URL), calls)
        }

    @Test
    fun `automatic scan failure stays idle and does not interrupt another tab`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = createViewModel()
            val id = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Page", 1L)
            viewModel.createTab(SECOND_PAGE_URL)
            viewModel.onPageFinished(id, FIRST_PAGE_URL, "Page", 1L)
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.tabs
                    .all { it.detectionState is WebDetectionState.Idle },
            )
        }

    @Test
    fun `late poster is included in detected snapshot without another probe`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val snapshots = MediaDetectionSnapshots()
            val viewModel = WebViewModel(FakeMediaDetectionRepository, navigation, SavedStateHandle(), snapshots)
            val id = viewModel.uiState.value.currentTabId
            val request = MediaResourceRequest("https://example.com/video.mp4")
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Page", 1L)
            viewModel.onMediaRequest(id, 1L, request)
            advanceUntilIdle()
            viewModel.onMediaRequest(id, 1L, request.copy(thumbnailUrl = "https://example.com/poster.jpg"))
            advanceUntilIdle()
            viewModel.openDetectedMedia()
            advanceUntilIdle()
            val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
            assertEquals(
                "https://example.com/poster.jpg",
                snapshots
                    .get(checkNotNull(key.snapshotId), key.url)
                    ?.candidates
                    ?.single()
                    ?.thumbnailUrl,
            )
        }

    @Test
    fun `inline playlist reaches the result snapshot once without fetching a blob url`() =
        runTest(mainDispatcherRule.dispatcher) {
            var inspections = 0
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) = error("Unexpected network lookup")

                    override suspend fun detectInlineHls(
                        playlist: InlineHls,
                        headers: Map<String, String>,
                    ): MediaDetectionResult {
                        inspections++
                        val candidate =
                            MediaCandidate("id", playlist.url, "", "application/x-mpegURL", null, inlineHls = playlist)
                        return MediaDetectionResult.Success("", listOf(candidate))
                    }
                }
            val navigation = SpyNavigationDispatcher()
            val snapshots = MediaDetectionSnapshots()
            val viewModel = WebViewModel(repository, navigation, SavedStateHandle(), snapshots)
            val tab = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(tab, FIRST_PAGE_URL, "Page", 7L)
            val playlist =
                checkNotNull(InlineHls.parse("#EXTM3U\n#EXTINF:2,\nhttps://example.org/a.jpg\n#EXT-X-ENDLIST"))
            val request = MediaResourceRequest(playlist.url, inlineHls = playlist)
            viewModel.onMediaRequest(tab, 6L, request)
            repeat(2) { viewModel.onMediaRequest(tab, 7L, request) }
            advanceUntilIdle()
            viewModel.openDetectedMedia()
            advanceUntilIdle()
            val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
            assertEquals(1, inspections)
            val snapshot = snapshots.get(checkNotNull(key.snapshotId), key.url)
            assertEquals(playlist, snapshot?.candidates?.single()?.inlineHls)
        }

    @Test
    fun `rescanning preserves captured headers in the result snapshot`() =
        runTest(mainDispatcherRule.dispatcher) {
            val mediaUrl = "https://example.com/video.mp4"
            val candidate = MediaCandidate("video", mediaUrl, "Video", "video/mp4", null)
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) = MediaDetectionResult.Success("Page", listOf(candidate))
                }
            val navigation = SpyNavigationDispatcher()
            val snapshots = MediaDetectionSnapshots()
            val viewModel = WebViewModel(repository, navigation, SavedStateHandle(), snapshots)
            val id = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(id, FIRST_PAGE_URL, "Page", 1L)
            val headers = mapOf("Cookie" to "session=test")
            viewModel.onMediaRequest(id, 1L, MediaResourceRequest(mediaUrl, headers))
            advanceUntilIdle()
            viewModel.scanCurrentTab()
            advanceUntilIdle()
            viewModel.openDetectedMedia()
            advanceUntilIdle()
            val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
            val result = snapshots.get(checkNotNull(key.snapshotId), key.url)
            assertEquals(headers, result?.candidates?.single()?.requestHeaders)
        }

    @Test
    fun `unknown resource probe budget does not hide later video requests`() =
        runTest {
            val viewModel = createViewModel()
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

    @Test
    fun `web accepts uppercase explicit schemes and still supplies a missing scheme`() {
        assertEquals("HTTP://example.com/video.mp4", "HTTP://example.com/video.mp4".normalizeAddress())
        assertEquals("https://example.com/video.mp4", "example.com/video.mp4".normalizeAddress())
    }

    @Test
    fun `video extension is read from the uri path only`() {
        assertTrue("https://example.com/video.mp4#player".hasVideoExtension())
        assertTrue("https://example.com/video.mp4?token=x#player".hasVideoExtension())
        assertEquals(false, "https://example.com/video.jpg#fake.mp4".hasVideoExtension())
    }

    @Test
    fun `tabs can be created selected and closed without leaving an empty list`() {
        val viewModel = createViewModel()

        viewModel.applyInitialUrl("example.com")
        val firstTabId = viewModel.uiState.value.currentTabId
        viewModel.createTab("https://media.w3.org")
        val secondTabId = viewModel.uiState.value.currentTabId

        assertEquals(2, viewModel.uiState.value.tabs.size)
        assertEquals(
            "https://media.w3.org",
            viewModel
                .uiState
                .value
                .currentTab
                ?.url,
        )

        viewModel.selectTab(firstTabId)
        viewModel.closeTab(firstTabId)

        assertEquals(secondTabId, viewModel.uiState.value.currentTabId)

        viewModel.closeTab(secondTabId)

        assertEquals(1, viewModel.uiState.value.tabs.size)
        assertNull(
            viewModel
                .uiState
                .value
                .currentTab
                ?.url,
        )
    }

    @Test
    fun `tab creation is bounded while preserving the current tab`() {
        val viewModel = createViewModel()

        repeat(MAX_WEB_TABS - 1) { viewModel.createTab("https://example.com/$it") }
        val currentTabId = viewModel.uiState.value.currentTabId
        viewModel.createTab("https://example.com/overflow")

        assertEquals(MAX_WEB_TABS, viewModel.uiState.value.tabs.size)
        assertEquals(currentTabId, viewModel.uiState.value.currentTabId)
    }

    @Test
    fun `media detection state belongs to its tab`() {
        val viewModel = createViewModel()
        val firstTabId = viewModel.uiState.value.currentTabId

        viewModel.onPageStarted(firstTabId, FIRST_PAGE_URL, "First", 1L)
        viewModel.onPageFinished(firstTabId, FIRST_PAGE_URL, "First", 1L)
        viewModel.onMediaRequest(firstTabId, 1L, "https://example.com/video.mp4")
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        viewModel.createTab()

        val firstTab =
            viewModel
                .uiState
                .value
                .tabs
                .first { it.id == firstTabId }
        assertEquals(WebDetectionState.Found(1), firstTab.detectionState)
        assertTrue(
            viewModel
                .uiState
                .value
                .currentTab
                ?.detectionState is WebDetectionState.Idle,
        )
    }

    @Test
    fun `x quality requests count as one detected video`() {
        val viewModel = createViewModel()
        val tabId = viewModel.uiState.value.currentTabId
        viewModel.onPageStarted(tabId, FIRST_PAGE_URL, "First", 1L)
        viewModel.onPageFinished(tabId, FIRST_PAGE_URL, "First", 1L)

        viewModel.onMediaRequest(
            tabId,
            1L,
            "https://video.twimg.com/ext_tw_video/123/pu/vid/180x320/low.mp4",
        )
        viewModel.onMediaRequest(
            tabId,
            1L,
            "https://video.twimg.com/ext_tw_video/123/pu/vid/360x640/medium.mp4",
        )
        viewModel.onMediaRequest(
            tabId,
            1L,
            "https://video.twimg.com/ext_tw_video/123/pu/vid/720x1280/high.mp4",
        )
        mainDispatcherRule.dispatcher.scheduler.runCurrent()

        assertEquals(
            WebDetectionState.Found(1),
            viewModel.uiState.value.currentTab
                ?.detectionState,
        )
    }

    @Test
    fun `tabs current selection and recent pages restore from saved state`() {
        val savedStateHandle = SavedStateHandle()
        val viewModel = createViewModel(savedStateHandle)
        val firstTabId = viewModel.uiState.value.currentTabId
        viewModel.navigateCurrentTab("example.com")
        viewModel.updatePage(firstTabId, "https://example.com/article", "Article")
        viewModel.createTab("https://media.w3.org")

        val restored = createViewModel(savedStateHandle).uiState.value

        assertEquals(2, restored.tabs.size)
        assertEquals("https://media.w3.org", restored.currentTab?.url)
        assertEquals(RecentPage("Article", "https://example.com/article"), restored.recentPages.single())
    }

    @Test
    fun `legacy localized empty tab title restores as display placeholder`() {
        val savedStateHandle =
            SavedStateHandle(
                mapOf(
                    "web-tab-ids" to longArrayOf(1L),
                    "web-tab-titles" to arrayListOf("새 탭"),
                ),
            )

        val restored = createViewModel(savedStateHandle).uiState.value

        assertEquals("", restored.currentTab?.title)
    }

    @Test
    fun `media detection failure restores after activity recreation`() =
        runTest(mainDispatcherRule.dispatcher) {
            val savedStateHandle = SavedStateHandle()
            val viewModel = createViewModel(savedStateHandle)
            viewModel.applyInitialUrl("https://example.com")

            viewModel.scanCurrentTab()
            advanceUntilIdle()

            val restored = createViewModel(savedStateHandle).uiState.value

            assertEquals(
                WebDetectionState.NotFound(UnsupportedReason.NO_MEDIA),
                restored.currentTab?.detectionState,
            )
        }

    @Test
    fun `shared origin is restricted to the original shared page`() =
        runTest(mainDispatcherRule.dispatcher) {
            for (page in listOf(FIRST_PAGE_URL, SECOND_PAGE_URL)) {
                val navigation = SpyNavigationDispatcher()
                val viewModel = WebViewModel(FakeMediaDetectionRepository, navigation, SavedStateHandle())
                viewModel.applyInitialUrl(FIRST_PAGE_URL, sharedLink = true)
                val tabId = viewModel.uiState.value.currentTabId
                viewModel.onPageStarted(tabId, page, "Page", 1L)
                viewModel.onPageFinished(tabId, page, "Page", 1L)
                viewModel.onMediaRequest(tabId, 1L, "https://example.com/video.mp4")
                runCurrent()

                viewModel.openDetectedMedia()
                advanceUntilIdle()

                val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
                assertEquals(page == FIRST_PAGE_URL, key.sharedLink)
            }
        }

    @Test
    fun `navigating another tab preserves shared origin after recreation`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val savedState = SavedStateHandle()
            val original = WebViewModel(FakeMediaDetectionRepository, navigation, savedState)
            original.applyInitialUrl(FIRST_PAGE_URL, sharedLink = true)
            val sharedTab = original.uiState.value.currentTabId
            original.createTab()
            original.navigateCurrentTab(SECOND_PAGE_URL)
            original.selectTab(sharedTab)
            val restored = WebViewModel(FakeMediaDetectionRepository, navigation, savedState)
            restored.onPageStarted(sharedTab, FIRST_PAGE_URL, "Shared", 1L)
            restored.onMediaRequest(sharedTab, 1L, "https://example.com/video.mp4")
            runCurrent()

            restored.openDetectedMedia()
            advanceUntilIdle()

            val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
            assertTrue(key.sharedLink)
        }

    @Test
    fun `returning to the shared page does not revive its original consent`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val viewModel = WebViewModel(FakeMediaDetectionRepository, navigation, SavedStateHandle())
            viewModel.applyInitialUrl(FIRST_PAGE_URL, sharedLink = true)
            val tabId = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(tabId, SECOND_PAGE_URL, "Other", 1L)
            viewModel.onPageStarted(tabId, FIRST_PAGE_URL, "Returned", 2L)
            viewModel.onMediaRequest(tabId, 2L, "https://example.com/video.mp4")
            runCurrent()

            viewModel.openDetectedMedia()
            advanceUntilIdle()

            val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
            assertEquals(false, key.sharedLink)
        }

    @Test
    fun `opening detected media captures the tab before dispatch`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val viewModel = WebViewModel(FakeMediaDetectionRepository, navigation, SavedStateHandle())
            viewModel.applyInitialUrl(FIRST_PAGE_URL, sharedLink = true)
            val tabId = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(tabId, FIRST_PAGE_URL, "Shared", 1L)
            viewModel.onMediaRequest(tabId, 1L, "https://example.com/video.mp4")
            runCurrent()

            viewModel.openDetectedMedia()
            viewModel.createTab(SECOND_PAGE_URL)
            advanceUntilIdle()

            val key = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
            assertEquals(FIRST_PAGE_URL, key.url)
            assertTrue(key.sharedLink)
        }

    @Test
    fun `detection result opens only after media is found`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val snapshots = MediaDetectionSnapshots()
            val viewModel = WebViewModel(FakeMediaDetectionRepository, navigation, SavedStateHandle(), snapshots)
            viewModel.applyInitialUrl("https://example.com")
            viewModel.onPageStarted(
                viewModel.uiState.value.currentTabId,
                "https://example.com",
                "Example",
                1L,
            )
            viewModel.onPageFinished(
                viewModel.uiState.value.currentTabId,
                "https://example.com",
                "Example",
                1L,
            )

            viewModel.openDetectedMedia()
            advanceUntilIdle()
            assertTrue(navigation.dispatched.isEmpty())

            viewModel.onMediaRequest(
                viewModel.uiState.value.currentTabId,
                1L,
                "https://example.com/video.mp4",
            )
            runCurrent()
            viewModel.openDetectedMedia()
            advanceUntilIdle()

            val destination = (navigation.dispatched.single() as NavigationEvent.Navigate).key as DetectionResultKey
            assertEquals("https://example.com", destination.url)
            assertTrue(destination.snapshotId != null)
            assertEquals(
                "https://example.com/video.mp4",
                snapshots
                    .get(checkNotNull(destination.snapshotId), destination.url)
                    ?.candidates
                    ?.single()
                    ?.url,
            )
        }

    @Test
    fun `page navigation clears media detected on the previous page`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = createViewModel()
            val tabId = viewModel.uiState.value.currentTabId
            viewModel.navigateCurrentTab(FIRST_PAGE_URL)
            viewModel.onPageStarted(tabId, FIRST_PAGE_URL, "First", 1L)
            viewModel.onPageFinished(tabId, FIRST_PAGE_URL, "First", 1L)
            viewModel.onMediaRequest(tabId, 1L, "https://example.com/first.mp4")
            runCurrent()

            viewModel.updatePage(tabId, SECOND_PAGE_URL, "Second")

            assertEquals(
                WebDetectionState.Idle,
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }

    @Test
    fun `current page media is collected during loading and stale generations are ignored`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = createViewModel()
            val tabId = viewModel.uiState.value.currentTabId
            viewModel.onPageStarted(tabId, FIRST_PAGE_URL, "First", 1L)

            viewModel.onMediaRequest(tabId, 1L, "https://example.com/first.mp4")
            runCurrent()
            assertEquals(
                WebDetectionState.Found(1),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )

            viewModel.onPageFinished(tabId, FIRST_PAGE_URL, "First", 1L)
            viewModel.onMediaRequest(tabId, 0L, "https://example.com/stale.mp4")
            viewModel.onMediaRequest(tabId, 1L, "https://example.com/first.mp4")
            runCurrent()
            assertEquals(
                WebDetectionState.Found(1),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }

    @Test
    fun `direct video url is detected when the page finishes`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = createViewModel()
            val tabId = viewModel.uiState.value.currentTabId
            val videoUrl = "https://example.com/direct.mp4"

            viewModel.onPageStarted(tabId, videoUrl, "Direct", 1L)
            viewModel.onPageFinished(tabId, videoUrl, "Direct", 1L)
            runCurrent()

            assertEquals(
                WebDetectionState.Found(1),
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }

    @Test
    fun `scan result from a previous page is ignored`() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository = ControllableMediaDetectionRepository()
            val viewModel = WebViewModel(repository, FakeNavigationDispatcher, SavedStateHandle())
            val tabId = viewModel.uiState.value.currentTabId
            viewModel.navigateCurrentTab(FIRST_PAGE_URL)
            viewModel.scanCurrentTab()
            runCurrent()

            viewModel.updatePage(tabId, SECOND_PAGE_URL, "Second")
            repository.complete(MediaDetectionResult.Unsupported(UnsupportedReason.NO_MEDIA))
            advanceUntilIdle()

            assertEquals(
                WebDetectionState.Idle,
                viewModel.uiState.value.currentTab
                    ?.detectionState,
            )
        }
}

private class ControllableMediaDetectionRepository : MediaDetectionRepository {
    private val result = CompletableDeferred<MediaDetectionResult>()

    override suspend fun detect(url: String): MediaDetectionResult = result.await()

    fun complete(value: MediaDetectionResult) {
        result.complete(value)
    }
}

private fun createViewModel(savedStateHandle: SavedStateHandle = SavedStateHandle()) =
    WebViewModel(FakeMediaDetectionRepository, FakeNavigationDispatcher, savedStateHandle)

private object FakeMediaDetectionRepository : MediaDetectionRepository {
    override suspend fun detect(url: String): MediaDetectionResult = MediaDetectionResult.Unsupported(UnsupportedReason.NO_MEDIA)
}

private object FakeNavigationDispatcher : NavigationDispatcher {
    override val events: Flow<NavigationEvent> = emptyFlow()

    override suspend fun dispatch(event: NavigationEvent) = Unit
}

private const val FIRST_PAGE_URL = "https://example.com/first"
private const val SECOND_PAGE_URL = "https://example.com/second"
private const val X_PAGE = "https://x.com/user/status/42"
private const val X_VIDEO = "https://video.twimg.com/ext_tw_video/123/vid/720/video.mp4?tag=1"
