package com.comst19.dambom.feature.detection.share

import com.comst19.dambom.core.common.net.DefaultMediaHeaderPolicy
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.domain.model.AppSettings
import com.comst19.dambom.core.domain.model.DownloadRequest
import com.comst19.dambom.core.domain.model.EnqueueDownloadsResult
import com.comst19.dambom.core.domain.model.MediaCandidate
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.MediaVariant
import com.comst19.dambom.core.domain.model.NetworkConnection
import com.comst19.dambom.core.domain.model.SharedLinkQuality
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.domain.repository.DownloadRepository
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.core.domain.repository.NetworkMonitor
import com.comst19.dambom.core.navigation.NavigationEvent
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.core.testing.SpyNavigationDispatcher
import com.comst19.dambom.feature.detection.DetectionSettingsRepository
import com.comst19.dambom.feature.detection.R
import com.comst19.dambom.feature.detection.RecordingDownloadRepository
import com.comst19.dambom.feature.detection.contract.ShareSaveUiState
import com.comst19.dambom.feature.home.api.HomeKey
import com.comst19.dambom.feature.web.api.WebKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ShareSaveViewModelTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    private val detection = FakeDetection()
    private val downloads = RecordingDownloadRepository()
    private val navigation = SpyNavigationDispatcher()
    private val network = MutableStateFlow(NetworkConnection.UNMETERED)

    @Test
    fun `single video uses the chosen quality and finishes only after enqueue returns`() =
        runTest(mainDispatcherRule.dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val gated = GatedDownloads(downloads, gate)
            val viewModel = viewModel(downloadRepository = gated)
            viewModel.start("Watch $PAGE_URL now")
            advanceUntilIdle()

            val choice = (viewModel.uiState.value as ShareSaveUiState.Choose).content
            assertEquals(PAGE_URL, detection.detected.single())
            assertFalse(choice.automaticDownloadPending)
            assertEquals(HIGH_URL, choice.selectedVariantUrls["1"])

            viewModel.selectVariant("1", LOW_URL)
            viewModel.save("Video")
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value is ShareSaveUiState.Submitting)

            gate.complete(Unit)
            advanceUntilIdle()
            val saved = viewModel.uiState.value as ShareSaveUiState.Saved
            assertEquals(UiText.Resource(R.string.detection_enqueue_added, listOf(1)), saved.message)
            val request = downloads.enqueued.single().single()
            assertEquals(LOW_URL, request.url)
            assertEquals(PAGE_URL, request.sourcePageUrl)
            assertTrue(navigation.dispatched.isEmpty())
        }

    @Test
    fun `saving twice enqueues once`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = viewModel()
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            viewModel.save("Video")
            viewModel.save("Video")
            advanceUntilIdle()
            assertEquals(1, downloads.enqueued.size)
        }

    @Test
    fun `automatic download is pending only for a single video and uses the configured quality`() =
        runTest(mainDispatcherRule.dispatcher) {
            val settings = AppSettings(sharedLinkAutoDownload = true, sharedLinkQuality = SharedLinkQuality.LOWEST)
            val single = viewModel(settings = settings)
            single.start(PAGE_URL)
            advanceUntilIdle()
            val singleChoice = (single.uiState.value as ShareSaveUiState.Choose).content
            assertTrue(singleChoice.automaticDownloadPending)
            assertEquals(LOW_URL, singleChoice.selectedVariantUrls["1"])
            single.consumeAutomaticDownload()
            assertFalse((single.uiState.value as ShareSaveUiState.Choose).content.automaticDownloadPending)

            detection.result = { MediaDetectionResult.Success("Page", listOf(video("1"), video("2"))) }
            val multiple = viewModel(settings = settings)
            multiple.start(PAGE_URL)
            advanceUntilIdle()
            val multipleChoice = (multiple.uiState.value as ShareSaveUiState.Choose).content
            assertFalse(multipleChoice.automaticDownloadPending)
            assertTrue(multipleChoice.selectedIds.isEmpty())
        }

    @Test
    fun `multiple videos save only the selected items`() =
        runTest(mainDispatcherRule.dispatcher) {
            detection.result = { MediaDetectionResult.Success("Page", listOf(video("1"), video("2"), video("3"))) }
            val viewModel = viewModel()
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            viewModel.save("Video")
            advanceUntilIdle()
            assertTrue(downloads.enqueued.isEmpty())

            viewModel.toggleCandidate("1")
            viewModel.toggleCandidate("3")
            viewModel.toggleCandidate("1")
            viewModel.toggleCandidate("2")
            viewModel.save("Video")
            advanceUntilIdle()
            assertEquals(listOf("Page · 2", "Page · 3"), downloads.enqueued.single().map { it.title })
        }

    @Test
    fun `duplicate only result reports duplicates`() =
        runTest(mainDispatcherRule.dispatcher) {
            val duplicates = EnqueueOverride(downloads) { EnqueueDownloadsResult(0, 1) }
            val viewModel = viewModel(downloadRepository = duplicates)
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            viewModel.save("Video")
            advanceUntilIdle()
            val saved = viewModel.uiState.value as ShareSaveUiState.Saved
            assertEquals(UiText.Resource(R.string.detection_enqueue_duplicates), saved.message)
        }

    @Test
    fun `enqueue failure keeps the choice and can be retried`() =
        runTest(mainDispatcherRule.dispatcher) {
            var fail = true
            val flaky =
                EnqueueOverride(downloads) {
                    if (fail) throw IOException("full")
                    downloads.enqueue(it)
                }
            val viewModel = viewModel(downloadRepository = flaky)
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            viewModel.save("Video")
            advanceUntilIdle()
            val choice = (viewModel.uiState.value as ShareSaveUiState.Choose).content
            assertTrue(choice.enqueueFailed)
            assertEquals(setOf("1"), choice.selectedIds)

            fail = false
            viewModel.save("Video")
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value is ShareSaveUiState.Saved)
        }

    @Test
    fun `protection found while saving ends with a terminal reason`() =
        runTest(mainDispatcherRule.dispatcher) {
            val stream = MediaCandidate("1", "https://example.com/stream", "Video", null, null)
            detection.result = { MediaDetectionResult.Success("Page", listOf(stream)) }
            detection.requestResult = MediaDetectionResult.Unsupported(UnsupportedReason.DRM_PROTECTED)
            val viewModel = viewModel()
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            viewModel.save("Video")
            advanceUntilIdle()
            assertEquals(ShareSaveUiState.Failed(UnsupportedReason.DRM_PROTECTED), viewModel.uiState.value)
            assertTrue(downloads.enqueued.isEmpty())
        }

    @Test
    fun `only blocked and invalid links withhold the browser`() =
        runTest(mainDispatcherRule.dispatcher) {
            val withoutBrowser =
                UnsupportedReason.entries.filter { reason ->
                    detection.result = { MediaDetectionResult.Unsupported(reason) }
                    val viewModel = viewModel()
                    viewModel.start(PAGE_URL)
                    advanceUntilIdle()
                    val state = viewModel.uiState.value as ShareSaveUiState.Failed
                    assertEquals(reason, state.reason)
                    !state.canOpenBrowser
                }
            assertEquals(
                setOf(
                    UnsupportedReason.INVALID_URL,
                    UnsupportedReason.DRM_PROTECTED,
                    UnsupportedReason.UNSUPPORTED_SERVICE,
                ),
                withoutBrowser.toSet(),
            )
        }

    @Test
    fun `detection exception offers the browser`() =
        runTest(mainDispatcherRule.dispatcher) {
            detection.result = { throw IOException("reset") }
            val viewModel = viewModel()
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            val state = viewModel.uiState.value as ShareSaveUiState.Failed
            assertEquals(null, state.reason)
            assertTrue(state.canOpenBrowser)
        }

    @Test
    fun `text without a link fails without detection`() =
        runTest(mainDispatcherRule.dispatcher) {
            for (text in listOf(null, "no link here")) {
                val viewModel = viewModel()
                viewModel.start(text)
                advanceUntilIdle()
                assertEquals(ShareSaveUiState.Failed(UnsupportedReason.INVALID_URL), viewModel.uiState.value)
            }
            assertTrue(detection.detected.isEmpty())
        }

    @Test
    fun `recreated activity does not detect again`() =
        runTest(mainDispatcherRule.dispatcher) {
            val viewModel = viewModel()
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            assertEquals(1, detection.detected.size)
        }

    @Test
    fun `offline share starts detection after reconnecting`() =
        runTest(mainDispatcherRule.dispatcher) {
            network.value = NetworkConnection.OFFLINE
            val viewModel = viewModel()
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            assertEquals(ShareSaveUiState.Loading, viewModel.uiState.value)
            assertTrue(detection.detected.isEmpty())

            network.value = NetworkConnection.METERED
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value is ShareSaveUiState.Choose)
        }

    @Test
    fun `browser request opens the shared page and only X posts open automatically`() =
        runTest(mainDispatcherRule.dispatcher) {
            detection.result = { MediaDetectionResult.Unsupported(UnsupportedReason.NO_MEDIA) }
            for ((url, autoOpenX) in listOf(PAGE_URL to false, X_URL to true)) {
                navigation.dispatched.clear()
                val viewModel = viewModel()
                viewModel.start(url)
                advanceUntilIdle()
                viewModel.requestBrowser()
                viewModel.requestBrowser()
                assertEquals(
                    listOf(NavigationEvent.NavigateTopLevel(HomeKey), NavigationEvent.PopTo(HomeKey)),
                    navigation.dispatched.take(2),
                )
                val keys =
                    navigation.dispatched
                        .filterIsInstance<NavigationEvent.Navigate>()
                        .map { it.key as WebKey }
                assertEquals(
                    List(2) { WebKey(url, sharedLink = true, autoOpenX = autoOpenX) },
                    keys.map { it.copy(requestId = null) },
                )
                assertNotEquals("The same link must open a fresh page", keys[0], keys[1])
            }
        }

    @Test
    fun `another link replaces the sheet while the previous save still completes`() =
        runTest(mainDispatcherRule.dispatcher) {
            val gate = CompletableDeferred<Unit>()
            val viewModel = viewModel(downloadRepository = GatedDownloads(downloads, gate))
            viewModel.start(PAGE_URL)
            advanceUntilIdle()
            viewModel.save("Video")
            advanceUntilIdle()

            viewModel.restart(X_URL)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf(PAGE_URL, X_URL), detection.detected)
            assertTrue(viewModel.uiState.value is ShareSaveUiState.Choose)
            assertEquals(1, downloads.enqueued.size)
        }

    private fun viewModel(
        settings: AppSettings = AppSettings(),
        downloadRepository: DownloadRepository = downloads,
    ) = ShareSaveViewModel(
        repository = detection,
        settingsRepository = DetectionSettingsRepository(settings),
        downloadRepository = downloadRepository,
        networkMonitor =
            object : NetworkMonitor {
                override val connection = network
            },
        navigation = navigation,
        headerPolicy = DefaultMediaHeaderPolicy,
    )
}

private class FakeDetection : MediaDetectionRepository {
    val detected = mutableListOf<String>()
    var result: () -> MediaDetectionResult = { MediaDetectionResult.Success("Page", listOf(video("1"))) }
    var requestResult: MediaDetectionResult? = null

    override suspend fun detect(url: String): MediaDetectionResult {
        detected += url
        return result()
    }

    override suspend fun detectRequest(
        url: String,
        headers: Map<String, String>,
    ): MediaDetectionResult = requestResult ?: detect(url)
}

private open class EnqueueOverride(
    delegate: DownloadRepository,
    private val onEnqueue: suspend (List<DownloadRequest>) -> EnqueueDownloadsResult,
) : DownloadRepository by delegate {
    override suspend fun enqueue(requests: List<DownloadRequest>) = onEnqueue(requests)
}

private class GatedDownloads(
    delegate: DownloadRepository,
    gate: CompletableDeferred<Unit>,
) : EnqueueOverride(
        delegate,
        {
            gate.await()
            delegate.enqueue(it)
        },
    )

private fun video(id: String) =
    MediaCandidate(
        id = id,
        url = HIGH_URL,
        title = "",
        mimeType = "video/mp4",
        contentLength = null,
        variants =
            listOf(
                MediaVariant(HIGH_URL, "video/mp4", null, "1080p"),
                MediaVariant(LOW_URL, "video/mp4", null, "360p"),
            ),
    )

private const val PAGE_URL = "https://example.com/page"
private const val X_URL = "https://x.com/i/status/42"
private const val HIGH_URL = "https://example.com/high.mp4"
private const val LOW_URL = "https://example.com/low.mp4"
