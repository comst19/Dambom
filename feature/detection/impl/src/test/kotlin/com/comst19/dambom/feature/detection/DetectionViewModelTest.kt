package com.comst19.dambom.feature.detection

import com.comst19.dambom.core.common.net.DefaultMediaHeaderPolicy
import com.comst19.dambom.core.common.net.MediaHeaderPolicy
import com.comst19.dambom.core.common.ui.AppEvent
import com.comst19.dambom.core.common.ui.AppEventBus
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.domain.model.AppSettings
import com.comst19.dambom.core.domain.model.DownloadRequest
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.model.EnqueueDownloadsResult
import com.comst19.dambom.core.domain.model.InlineHls
import com.comst19.dambom.core.domain.model.LibrarySort
import com.comst19.dambom.core.domain.model.MediaCandidate
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.MediaVariant
import com.comst19.dambom.core.domain.model.SharedLinkQuality
import com.comst19.dambom.core.domain.model.ThemeMode
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.domain.repository.DownloadRepository
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.core.domain.repository.MediaDetectionSnapshots
import com.comst19.dambom.core.domain.repository.SettingsRepository
import com.comst19.dambom.core.navigation.NavigationDispatcher
import com.comst19.dambom.core.navigation.NavigationEvent
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.core.testing.SpyNavigationDispatcher
import com.comst19.dambom.feature.detection.contract.DetectionUiState
import com.comst19.dambom.feature.downloads.api.DownloadsKey
import com.comst19.dambom.feature.web.api.WebKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DetectionViewModelTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test fun `selected requests retain source order and original title numbering`() =
        runTest(mainDispatcherRule.dispatcher) {
            val candidates =
                (1..3).map {
                    MediaCandidate("id$it", "https://example.com/$it.mp4", "", "video/mp4", null)
                }
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) = MediaDetectionResult.Success("Page", candidates)
                }
            val downloads = RecordingDownloadRepository()
            val model = testDetectionViewModel(repository, downloads, SpyNavigationDispatcher(), AppEventBus())
            model.detect(SOURCE_URL)
            advanceUntilIdle()
            model.toggleCandidate("id3")
            model.toggleCandidate("id1")
            model.downloadSelected("Video")
            advanceUntilIdle()
            val requests = downloads.enqueued.single()
            assertEquals(listOf("Page · 1", "Page · 3"), requests.map { it.title })
            assertEquals(listOf(candidates[0].url, candidates[2].url), requests.map { it.url })
            assertTrue(requests.all { it.sourcePageUrl == SOURCE_URL })
        }

    @Test
    fun `mixed results preserve clear downloads`() =
        runTest(mainDispatcherRule.dispatcher) {
            val clear = MediaCandidate("clear", MEDIA_URL, "Clear video", "video/mp4", null)
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) =
                        MediaDetectionResult.Success("Mixed", listOf(clear), hasProtectedMedia = true)
                }
            val downloads = RecordingDownloadRepository()
            val viewModel = testDetectionViewModel(repository, downloads, SpyNavigationDispatcher(), AppEventBus())
            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            val state = viewModel.uiState.value as DetectionUiState.Content
            assertTrue(state.hasProtectedMedia)
            assertEquals(listOf(clear), state.candidates)
            viewModel.downloadSelected("Video")
            advanceUntilIdle()
            assertEquals(
                MEDIA_URL,
                downloads.enqueued
                    .single()
                    .single()
                    .url,
            )
        }

    @Test
    fun `final DRM resolution prevents enqueue`() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) =
                        MediaDetectionResult.Success(
                            "Page",
                            listOf(MediaCandidate("stream", "https://example.com/stream", "Video", null, null)),
                        )

                    override suspend fun detectRequest(
                        url: String,
                        headers: Map<String, String>,
                    ): MediaDetectionResult = MediaDetectionResult.Unsupported(UnsupportedReason.DRM_PROTECTED)
                }
            val downloads = RecordingDownloadRepository()
            val viewModel = testDetectionViewModel(repository, downloads, SpyNavigationDispatcher(), AppEventBus())
            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            viewModel.downloadSelected("Video")
            advanceUntilIdle()
            assertEquals(
                DetectionUiState.Unsupported(UnsupportedReason.DRM_PROTECTED),
                viewModel.uiState.value,
            )
            assertTrue(downloads.enqueued.isEmpty())
        }

    @Test
    fun `DRM and unsupported service stay on a terminal explanation without auto download or browser fallback`() =
        runTest(mainDispatcherRule.dispatcher) {
            for (reason in listOf(
                UnsupportedReason.DRM_PROTECTED,
                UnsupportedReason.UNSUPPORTED_SERVICE,
            )) {
                val repository =
                    object : MediaDetectionRepository {
                        override suspend fun detect(url: String) = MediaDetectionResult.Unsupported(reason)
                    }
                val navigation = SpyNavigationDispatcher()
                val downloads = RecordingDownloadRepository()
                val viewModel =
                    testDetectionViewModel(
                        repository,
                        downloads,
                        navigation,
                        AppEventBus(),
                        settings = AppSettings(sharedLinkAutoDownload = true),
                    )
                viewModel.detect(SOURCE_URL, sharedLink = true)
                advanceUntilIdle()
                viewModel.downloadSelected("Video")
                advanceUntilIdle()
                assertEquals(DetectionUiState.Unsupported(reason), viewModel.uiState.value)
                assertTrue(navigation.dispatched.isEmpty())
                assertTrue(downloads.enqueued.isEmpty())
            }
        }

    @Test
    fun `failed format resolution restores submission state and permits retry`() =
        runTest(mainDispatcherRule.dispatcher) {
            val candidate = MediaCandidate("stream", "https://example.com/stream", "Video", null, null)
            var failProbe = true
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) = MediaDetectionResult.Success("Page", listOf(candidate))

                    override suspend fun detectRequest(
                        url: String,
                        headers: Map<String, String>,
                    ): MediaDetectionResult {
                        check(!failProbe) { "Resolution failed" }
                        return MediaDetectionResult.Success("Page", listOf(candidate.copy(mimeType = "video/mp4")))
                    }
                }
            val downloads = RecordingDownloadRepository()
            val viewModel = testDetectionViewModel(repository, downloads, SpyNavigationDispatcher(), AppEventBus())
            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            viewModel.downloadSelected("Video")
            advanceUntilIdle()
            val failed = viewModel.uiState.value as DetectionUiState.Content
            assertEquals(false, failed.isSubmitting)
            assertEquals(true, failed.enqueueFailed)
            assertTrue(downloads.enqueued.isEmpty())
            failProbe = false
            viewModel.downloadSelected("Video")
            advanceUntilIdle()
            assertEquals(1, downloads.enqueued.size)
        }

    @Test
    fun `untyped extensionless HTML media is classified before enqueue`() =
        runTest(mainDispatcherRule.dispatcher) {
            val mediaUrl = "https://example.com/signed-stream"
            val candidate = MediaCandidate("stream", mediaUrl, "Video", null, null)
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) = MediaDetectionResult.Success("Page", listOf(candidate))

                    override suspend fun detectRequest(
                        url: String,
                        headers: Map<String, String>,
                    ) = MediaDetectionResult.Success("Page", listOf(candidate.copy(mimeType = "application/x-mpegURL")))
                }
            val downloads = RecordingDownloadRepository()
            val viewModel = testDetectionViewModel(repository, downloads, SpyNavigationDispatcher(), AppEventBus())
            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            viewModel.downloadSelected("Video")
            advanceUntilIdle()
            val request = downloads.enqueued.single().single()
            assertEquals("application/x-mpegURL", request.mimeType)
            assertEquals(mediaUrl, request.url)
        }

    @Test
    fun `only opted in shared links request automatic download`() =
        runTest(mainDispatcherRule.dispatcher) {
            for ((shared, enabled) in listOf(false to true, true to true, true to false)) {
                val viewModel =
                    testDetectionViewModel(
                        SuccessfulDetectionRepository,
                        RecordingDownloadRepository(),
                        SpyNavigationDispatcher(),
                        AppEventBus(),
                        settings =
                            AppSettings(sharedLinkAutoDownload = enabled),
                    )
                viewModel.detect(SOURCE_URL, sharedLink = shared)
                advanceUntilIdle()
                val state = viewModel.uiState.value as DetectionUiState.Content
                assertEquals(shared && enabled, state.automaticDownloadPending)
                assertEquals(shared && enabled, state.automaticQuality)
                viewModel.consumeAutomaticDownload()
                assertEquals(false, (viewModel.uiState.value as DetectionUiState.Content).automaticDownloadPending)
            }
        }

    @Test
    fun `multiple shared videos need selection but use automatic quality`() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String): MediaDetectionResult {
                        val result =
                            SuccessfulDetectionRepository.detect(url) as MediaDetectionResult.Success
                        val second = result.candidates.first().copy(id = "second")
                        return result.copy(candidates = result.candidates + second)
                    }
                }
            val viewModel =
                testDetectionViewModel(
                    repository,
                    RecordingDownloadRepository(),
                    SpyNavigationDispatcher(),
                    AppEventBus(),
                    settings =
                        AppSettings(sharedLinkAutoDownload = true),
                )
            viewModel.detect(SOURCE_URL, sharedLink = true)
            advanceUntilIdle()
            val state = viewModel.uiState.value as DetectionUiState.Content
            assertTrue(state.selectedIds.isEmpty())
            assertEquals(false, state.automaticDownloadPending)
            assertEquals(true, state.automaticQuality)
        }

    @Test
    fun `web playlist is retained when the selected candidate is queued`() =
        runTest(mainDispatcherRule.dispatcher) {
            val playlist =
                checkNotNull(InlineHls.parse("#EXTM3U\n#EXTINF:2,\nhttps://example.org/a.jpg\n#EXT-X-ENDLIST"))
            val candidate =
                MediaCandidate("id", playlist.url, "Page", "application/x-mpegURL", null, inlineHls = playlist)
            val snapshots = MediaDetectionSnapshots()
            val id = snapshots.save(SOURCE_URL, MediaDetectionResult.Success("Page", listOf(candidate)))
            val downloads = RecordingDownloadRepository()
            val viewModel =
                testDetectionViewModel(
                    SuccessfulDetectionRepository,
                    downloads,
                    SpyNavigationDispatcher(),
                    AppEventBus(),
                    snapshots,
                )
            viewModel.detect(SOURCE_URL, id)
            advanceUntilIdle()
            viewModel.downloadSelected("Video")
            advanceUntilIdle()
            val request = downloads.enqueued.single().single()
            assertEquals(playlist, request.inlineHls)
        }

    @Test
    fun `web snapshot is displayed without fetching its page again`() =
        runTest(mainDispatcherRule.dispatcher) {
            val snapshots = MediaDetectionSnapshots()
            val result = SuccessfulDetectionRepository.detect(SOURCE_URL) as MediaDetectionResult.Success
            val snapshotId = snapshots.save(SOURCE_URL, result)
            val viewModel =
                testDetectionViewModel(
                    object : MediaDetectionRepository {
                        override suspend fun detect(url: String): MediaDetectionResult {
                            error("Page must not be fetched")
                        }
                    },
                    RecordingDownloadRepository(),
                    SpyNavigationDispatcher(),
                    AppEventBus(),
                    snapshots,
                )
            viewModel.detect(SOURCE_URL, snapshotId)
            advanceUntilIdle()
            assertEquals(result.candidates, (viewModel.uiState.value as DetectionUiState.Content).candidates)
        }

    @Test
    fun `an evicted or process lost snapshot falls back to page detection`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel =
                testDetectionViewModel(
                    SuccessfulDetectionRepository,
                    RecordingDownloadRepository(),
                    SpyNavigationDispatcher(),
                    AppEventBus(),
                    MediaDetectionSnapshots(),
                )
            viewModel.detect(SOURCE_URL, "snapshot-before-process-death")
            advanceUntilIdle()
            assertEquals(
                MEDIA_URL,
                (viewModel.uiState.value as DetectionUiState.Content).candidates.single().url,
            )
        }

    @Test
    fun `selected candidates are queued and downloads screen replaces detection`() =
        runTest(mainDispatcherRule.dispatcher) {
            val downloads = RecordingDownloadRepository()
            val navigation = SpyNavigationDispatcher()
            val viewModel = testDetectionViewModel(SuccessfulDetectionRepository, downloads, navigation, AppEventBus())

            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            viewModel.downloadSelected("Web video")
            advanceUntilIdle()

            assertEquals(listOf(MEDIA_URL), downloads.enqueued.single().map(DownloadRequest::url))
            assertEquals(listOf(MEDIA_QUALITY), downloads.enqueued.single().map(DownloadRequest::quality))
            assertTrue(
                downloads.enqueued
                    .single()
                    .single()
                    .id != "video-1",
            )
            assertEquals(NavigationEvent.Replace(DownloadsKey), navigation.dispatched.last())
        }

    @Test
    fun `different qualities of the same candidate use different task ids`() =
        runTest(mainDispatcherRule.dispatcher) {
            val downloads = RecordingDownloadRepository()
            for (url in listOf(MEDIA_URL, LOW_MEDIA_URL)) {
                val viewModel =
                    testDetectionViewModel(
                        SuccessfulDetectionRepository,
                        downloads,
                        SpyNavigationDispatcher(),
                        AppEventBus(),
                    )
                viewModel.detect(SOURCE_URL)
                advanceUntilIdle()
                viewModel.selectVariant("video-1", url)
                viewModel.downloadSelected("Web video")
                advanceUntilIdle()
            }
            val requests = downloads.enqueued.flatten()
            assertEquals(2, requests.map(DownloadRequest::id).distinct().size)
            assertEquals(listOf(MEDIA_URL, LOW_MEDIA_URL), requests.map(DownloadRequest::url))
        }

    @Test
    fun `selected video downloads the chosen quality variant`() =
        runTest(mainDispatcherRule.dispatcher) {
            val downloads = RecordingDownloadRepository()
            val viewModel =
                testDetectionViewModel(
                    SuccessfulDetectionRepository,
                    downloads,
                    SpyNavigationDispatcher(),
                    AppEventBus(),
                )

            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            viewModel.selectVariant("video-1", LOW_MEDIA_URL)
            viewModel.downloadSelected("Web video")
            advanceUntilIdle()

            assertEquals(listOf(LOW_MEDIA_URL), downloads.enqueued.single().map(DownloadRequest::url))
            assertEquals(listOf(LOW_MEDIA_QUALITY), downloads.enqueued.single().map(DownloadRequest::quality))
        }

    @Test
    fun `multiple selected videos emit one batch feedback event`() =
        runTest(mainDispatcherRule.dispatcher) {
            val events = AppEventBus()
            val feedback =
                backgroundScope.async(
                    context = UnconfinedTestDispatcher(testScheduler),
                    start = CoroutineStart.UNDISPATCHED,
                ) {
                    events.events.first()
                }
            val viewModel =
                testDetectionViewModel(
                    MultipleVideoDetectionRepository,
                    RecordingDownloadRepository(),
                    SpyNavigationDispatcher(),
                    events,
                )

            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            viewModel.toggleCandidate("video-1")
            viewModel.toggleCandidate("video-2")
            viewModel.downloadSelected("Web video")
            advanceUntilIdle()

            assertTrue(feedback.isCompleted)
            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.detection_enqueue_added, listOf(2))),
                feedback.await(),
            )
        }

    @Test
    fun `multiple detected videos require an explicit selection`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel =
                testDetectionViewModel(
                    MultipleVideoDetectionRepository,
                    RecordingDownloadRepository(),
                    SpyNavigationDispatcher(),
                    AppEventBus(),
                )

            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()

            val content = viewModel.uiState.value as DetectionUiState.Content
            assertTrue(content.selectedIds.isEmpty())
        }

    @Test
    fun `automatic X fallback preserves sharing but explicit browsing stays manual`() =
        runTest(mainDispatcherRule.dispatcher) {
            val url = "https://mobile.twitter.com/user/status/123/video/1?s=20"
            val navigation = SpyNavigationDispatcher()
            val viewModel =
                testDetectionViewModel(
                    UnsupportedDetectionRepository,
                    RecordingDownloadRepository(),
                    navigation,
                    AppEventBus(),
                )
            viewModel.detect(url, sharedLink = true)
            advanceUntilIdle()
            assertEquals(
                NavigationEvent.Replace(WebKey(url, sharedLink = true, autoOpenX = true)),
                navigation.dispatched.single(),
            )
            viewModel.openInWeb()
            advanceUntilIdle()
            assertEquals(NavigationEvent.Replace(WebKey(url, sharedLink = true)), navigation.dispatched.last())
        }

    @Test
    fun `lost X snapshot returns to existing browser when page detection fails`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val vm =
                testDetectionViewModel(
                    UnsupportedDetectionRepository,
                    RecordingDownloadRepository(),
                    navigation,
                    AppEventBus(),
                )
            vm.detect("https://x.com/user/status/42", snapshotId = "lost")
            advanceUntilIdle()
            assertEquals(NavigationEvent.Back, navigation.dispatched.single())
        }

    @Test
    fun `web fallback stays silent for pending media but reports connection and access errors`() =
        runTest(mainDispatcherRule.dispatcher) {
            val cases =
                mapOf(
                    UnsupportedReason.NO_MEDIA to null,
                    UnsupportedReason.UNSUPPORTED_FORMAT to null,
                    UnsupportedReason.NETWORK_ERROR to R.string.detection_network_error,
                    UnsupportedReason.ACCESS_RESTRICTED to R.string.detection_access_restricted,
                )
            for ((reason, expected) in cases) {
                val navigation = SpyNavigationDispatcher()
                val events = AppEventBus()
                val feedback = backgroundScope.async(start = CoroutineStart.UNDISPATCHED) { events.events.first() }
                val repository =
                    object : MediaDetectionRepository {
                        override suspend fun detect(url: String) = MediaDetectionResult.Unsupported(reason)
                    }
                val model = testDetectionViewModel(repository, RecordingDownloadRepository(), navigation, events)
                model.detect(SOURCE_URL)
                advanceUntilIdle()
                runCurrent()
                assertEquals(NavigationEvent.Replace(WebKey(SOURCE_URL)), navigation.dispatched.single())
                assertEquals(expected != null, feedback.isCompleted)
                if (expected != null) assertEquals(AppEvent.ShowSnackbar(UiText.Resource(expected)), feedback.await())
            }
        }

    @Test
    fun `unexpected detection failure explains fallback without claiming a network error`() =
        runTest(mainDispatcherRule.dispatcher) {
            val navigation = SpyNavigationDispatcher()
            val events = AppEventBus()
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String): MediaDetectionResult = error("Parser failure")
                }
            val viewModel = testDetectionViewModel(repository, RecordingDownloadRepository(), navigation, events)

            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()

            assertEquals(NavigationEvent.Replace(WebKey(SOURCE_URL)), navigation.dispatched.last())
            assertEquals(AppEvent.ShowSnackbar(UiText.Resource(R.string.detection_failed)), events.events.first())
        }

    @Test
    fun `older detection result cannot replace the latest request`() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository = ControllableDetectionRepository()
            val viewModel =
                testDetectionViewModel(
                    repository,
                    RecordingDownloadRepository(),
                    SpyNavigationDispatcher(),
                    AppEventBus(),
                )

            viewModel.detect(FIRST_SOURCE_URL)
            runCurrent()
            viewModel.detect(SECOND_SOURCE_URL)
            runCurrent()

            repository.complete(SECOND_SOURCE_URL, successfulResult("second"))
            runCurrent()
            repository.complete(FIRST_SOURCE_URL, successfulResult("first"))
            advanceUntilIdle()

            assertEquals("second", (viewModel.uiState.value as DetectionUiState.Content).pageTitle)
        }

    @Test
    fun `same url can be detected again after network becomes unavailable`() =
        runTest(mainDispatcherRule.dispatcher) {
            val repository = ControllableDetectionRepository()
            val viewModel =
                testDetectionViewModel(
                    repository,
                    RecordingDownloadRepository(),
                    SpyNavigationDispatcher(),
                    AppEventBus(),
                )

            viewModel.detect(SOURCE_URL)
            runCurrent()
            viewModel.setNetworkUnavailable()
            viewModel.detect(SOURCE_URL)
            runCurrent()

            assertEquals(listOf(SOURCE_URL, SOURCE_URL), repository.requestedUrls)
        }

    @Test
    fun `download requests prefer variant own headers and filter fallback candidate headers by origin`() =
        runTest(mainDispatcherRule.dispatcher) {
            val crossOriginVariant = MediaVariant("https://cdn.other.example/low.mp4", "video/mp4", 512L, "Low")
            val candidates = headerResolutionCandidates(crossOriginVariant)
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) = MediaDetectionResult.Success("Page", candidates)
                }
            val downloads = RecordingDownloadRepository()
            val viewModel = testDetectionViewModel(repository, downloads, SpyNavigationDispatcher(), AppEventBus())
            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            viewModel.selectVariant("fallback", crossOriginVariant.selectionId)
            viewModel.toggleCandidate("fallback")
            viewModel.toggleCandidate("own")
            viewModel.downloadSelected("Video")
            advanceUntilIdle()
            assertEquals(
                listOf(
                    mapOf("user-agent" to "DownloadAgent", "referer" to "https://origin.example/page"),
                    mapOf("cookie" to "variant=1", "authorization" to "Bearer variant"),
                ),
                downloads.enqueued.single().map { it.requestHeaders },
            )
        }

    private fun headerResolutionCandidates(crossOriginVariant: MediaVariant): List<MediaCandidate> {
        val ownHeaderVariant =
            MediaVariant(
                url = "https://cdn.other.example/high.mp4",
                mimeType = "video/mp4",
                contentLength = 1024L,
                quality = "High",
                requestHeaders = mapOf("Cookie" to "variant=1", "Authorization" to "Bearer variant"),
            )
        return listOf(
            MediaCandidate(
                id = "fallback",
                url = "https://origin.example/master.mp4",
                title = "Fallback",
                mimeType = "video/mp4",
                contentLength = 1024L,
                requestHeaders =
                    mapOf(
                        "Cookie" to "session=secret",
                        "Authorization" to "Bearer secret",
                        "User-Agent" to "DownloadAgent",
                        "Referer" to "https://origin.example/page",
                    ),
                variants =
                    listOf(
                        MediaVariant("https://origin.example/master.mp4", "video/mp4", 1024L, "High"),
                        crossOriginVariant,
                    ),
            ),
            MediaCandidate(
                id = "own",
                url = "https://origin.example/own-master.mp4",
                title = "Own",
                mimeType = "video/mp4",
                contentLength = 1024L,
                requestHeaders = mapOf("Cookie" to "candidate=1", "User-Agent" to "CandidateAgent"),
                variants = listOf(ownHeaderVariant),
            ),
        )
    }

    @Test
    fun `extensionless download variant filters resolved headers across origins`() =
        runTest(mainDispatcherRule.dispatcher) {
            val candidate =
                MediaCandidate(
                    id = "dynamic",
                    url = "https://origin.example/watch/123",
                    title = "Dynamic",
                    mimeType = null,
                    contentLength = null,
                    quality = "720p",
                    requestHeaders =
                        mapOf(
                            "Cookie" to "session=secret",
                            "Authorization" to "Bearer secret",
                            "User-Agent" to "ResolveAgent",
                        ),
                )
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) = MediaDetectionResult.Success("Page", listOf(candidate))

                    override suspend fun detectRequest(
                        url: String,
                        headers: Map<String, String>,
                    ): MediaDetectionResult =
                        MediaDetectionResult.Success(
                            "Resolved",
                            listOf(
                                MediaCandidate(
                                    id = "resolved",
                                    url = "https://cdn.other.example/stream.mp4",
                                    title = "Resolved",
                                    mimeType = "video/mp4",
                                    contentLength = 2048L,
                                ),
                            ),
                        )
                }
            val downloads = RecordingDownloadRepository()
            val viewModel = testDetectionViewModel(repository, downloads, SpyNavigationDispatcher(), AppEventBus())

            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            viewModel.downloadSelected("Video")
            advanceUntilIdle()

            val request = downloads.enqueued.single().single()
            assertEquals("https://cdn.other.example/stream.mp4", request.url)
            assertEquals(mapOf("user-agent" to "ResolveAgent"), request.requestHeaders)
        }

    @Test
    fun `download preserves credentials on canonicalized same origin and uses injected header policy`() =
        runTest(mainDispatcherRule.dispatcher) {
            val punycodeVariant = MediaVariant("https://xn--bcher-kva.example/720.mp4", "video/mp4", 1024L, "720p")
            val candidate =
                MediaCandidate(
                    id = "idn-video",
                    url = "https://bücher.example/master.m3u8",
                    title = "IDN Video",
                    mimeType = "video/mp4",
                    contentLength = 2048L,
                    requestHeaders =
                        mapOf(
                            "Cookie" to "session=secret",
                            "Authorization" to "Bearer secret",
                            "User-Agent" to "DownloadAgent",
                        ),
                    variants =
                        listOf(
                            MediaVariant("https://bücher.example/master.m3u8", "video/mp4", 2048L, "High"),
                            punycodeVariant,
                        ),
                )
            val repository =
                object : MediaDetectionRepository {
                    override suspend fun detect(url: String) = MediaDetectionResult.Success("Page", listOf(candidate))
                }
            val downloads = RecordingDownloadRepository()
            var policyCalls = 0
            val policy =
                object : MediaHeaderPolicy {
                    override fun mediaHeadersForUrl(
                        headers: Map<String, String>,
                        sourceUrl: String,
                        targetUrl: String,
                    ): Map<String, String> {
                        policyCalls++
                        return DefaultMediaHeaderPolicy.mediaHeadersForUrl(headers, sourceUrl, targetUrl)
                    }
                }
            val viewModel =
                testDetectionViewModel(
                    repository = repository,
                    downloadRepository = downloads,
                    navigation = SpyNavigationDispatcher(),
                    appEventBus = AppEventBus(),
                    headerPolicy = policy,
                )

            viewModel.detect(SOURCE_URL)
            advanceUntilIdle()
            viewModel.selectVariant("idn-video", punycodeVariant.selectionId)
            viewModel.downloadSelected("Video")
            advanceUntilIdle()

            assertEquals(1, policyCalls)
            assertEquals(
                mapOf(
                    "cookie" to "session=secret",
                    "authorization" to "Bearer secret",
                    "user-agent" to "DownloadAgent",
                ),
                downloads.enqueued
                    .single()
                    .single()
                    .requestHeaders,
            )
        }
}

private class ControllableDetectionRepository : MediaDetectionRepository {
    private val results = mutableMapOf<String, CompletableDeferred<MediaDetectionResult>>()
    val requestedUrls = mutableListOf<String>()

    override suspend fun detect(url: String): MediaDetectionResult {
        requestedUrls += url
        val result = CompletableDeferred<MediaDetectionResult>().also { results[url] = it }
        return withContext(NonCancellable) { result.await() }
    }

    fun complete(
        url: String,
        result: MediaDetectionResult,
    ) {
        checkNotNull(results[url]).complete(result)
    }
}

private fun successfulResult(title: String): MediaDetectionResult =
    MediaDetectionResult.Success(
        pageTitle = title,
        candidates = listOf(MediaCandidate("$title-id", "$MEDIA_URL?$title", title, "video/mp4", null)),
    )

private object SuccessfulDetectionRepository : MediaDetectionRepository {
    override suspend fun detect(url: String): MediaDetectionResult =
        MediaDetectionResult.Success(
            pageTitle = "테스트 영상",
            candidates =
                listOf(
                    MediaCandidate(
                        id = "video-1",
                        url = MEDIA_URL,
                        title = "video",
                        mimeType = "video/mp4",
                        contentLength = 1024L,
                        quality = MEDIA_QUALITY,
                        variants =
                            listOf(
                                MediaVariant(MEDIA_URL, "video/mp4", 1024L, MEDIA_QUALITY),
                                MediaVariant(LOW_MEDIA_URL, "video/mp4", 512L, LOW_MEDIA_QUALITY),
                            ),
                    ),
                ),
        )
}

private object MultipleVideoDetectionRepository : MediaDetectionRepository {
    override suspend fun detect(url: String): MediaDetectionResult =
        MediaDetectionResult.Success(
            pageTitle = "여러 영상",
            candidates =
                listOf(
                    MediaCandidate("video-1", "$MEDIA_URL?item=1", "video 1", "video/mp4", null),
                    MediaCandidate("video-2", "$MEDIA_URL?item=2", "video 2", "video/mp4", null),
                ),
        )
}

private object UnsupportedDetectionRepository : MediaDetectionRepository {
    override suspend fun detect(url: String): MediaDetectionResult =
        MediaDetectionResult.Unsupported(com.comst19.dambom.core.domain.model.UnsupportedReason.NO_MEDIA)
}

internal class RecordingDownloadRepository : DownloadRepository {
    override val downloads: Flow<List<DownloadTask>> = flowOf(emptyList())
    val enqueued = mutableListOf<List<DownloadRequest>>()

    override suspend fun setPrivate(
        ids: Set<String>,
        isPrivate: Boolean,
    ) = Unit

    override suspend fun enqueue(requests: List<DownloadRequest>): EnqueueDownloadsResult {
        enqueued += requests
        return EnqueueDownloadsResult(requests.size, 0)
    }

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

private const val SOURCE_URL = "https://example.com/page"
private const val FIRST_SOURCE_URL = "https://example.com/first"
private const val SECOND_SOURCE_URL = "https://example.com/second"
private const val MEDIA_URL = "https://example.com/video.mp4"
private const val LOW_MEDIA_URL = "https://example.com/video-low.mp4"
private const val MEDIA_QUALITY = "720×1280 · 2176 kbps"
private const val LOW_MEDIA_QUALITY = "360×640 · 832 kbps"

@Suppress("LongParameterList")
private fun testDetectionViewModel(
    repository: MediaDetectionRepository,
    downloadRepository: DownloadRepository,
    navigation: NavigationDispatcher,
    appEventBus: AppEventBus,
    snapshots: MediaDetectionSnapshots = MediaDetectionSnapshots(),
    settings: AppSettings = AppSettings(),
    headerPolicy: MediaHeaderPolicy = DefaultMediaHeaderPolicy,
): DetectionViewModel =
    DetectionViewModel(
        repository = repository,
        settingsRepository = DetectionSettingsRepository(settings),
        downloadRepository = downloadRepository,
        navigation = navigation,
        appEventBus = appEventBus,
        snapshots = snapshots,
        headerPolicy = headerPolicy,
    )

internal class DetectionSettingsRepository(
    private val value: AppSettings,
) : SettingsRepository {
    override val settings = flowOf(value)

    override suspend fun setPlaybackSpeed(speed: Float) = Unit

    override suspend fun setThemeMode(mode: ThemeMode) = Unit

    override suspend fun setClipboardSuggestion(
        promptShown: Boolean,
        enabled: Boolean,
    ) = Unit

    override suspend fun setWifiOnlyDownloads(enabled: Boolean) = Unit

    override suspend fun setDownloadLocation(
        enabled: Boolean,
        treeUri: String?,
    ) = Unit

    override suspend fun setSharedLinkAutoDownload(enabled: Boolean) = Unit

    override suspend fun setSharedLinkQuality(
        quality: SharedLinkQuality,
        resolution: Int,
    ) = Unit

    override suspend fun setAutoExportCompletedDownloads(enabled: Boolean) = Unit

    override suspend fun setContinuousPlayback(enabled: Boolean) = Unit

    override suspend fun setLibrarySort(sort: LibrarySort) = Unit
}
