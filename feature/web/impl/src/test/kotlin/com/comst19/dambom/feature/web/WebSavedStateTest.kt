package com.comst19.dambom.feature.web

import androidx.lifecycle.SavedStateHandle
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.navigation.NavigationEvent
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.core.testing.SpyNavigationDispatcher
import com.comst19.dambom.feature.detection.api.DetectionResultKey
import com.comst19.dambom.feature.web.contract.RecentPage
import com.comst19.dambom.feature.web.contract.WebDetectionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WebSavedStateTest {
    @get:Rule val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `restoring oversized web metadata keeps valid pairs and never navigates a partial URL`() {
        val saved = SavedStateHandle()
        val vm = createWebViewModel(saved)
        val id = vm.uiState.value.currentTabId
        val longTitle = "T".repeat(65_536)
        val longUrl = "https://example.com/?" + "q".repeat(32_768)
        vm.updatePage(id, FIRST_PAGE_URL, longTitle)
        vm.createTab()
        vm.updatePage(vm.uiState.value.currentTabId, longUrl, "Oversized")
        assertEquals(
            longUrl.length,
            vm.uiState.value.currentTab
                ?.url
                ?.length,
        )

        val restored = createWebViewModel(saved).uiState.value
        assertEquals(
            512,
            restored.tabs
                .first()
                .title.length,
        )
        assertEquals(FIRST_PAGE_URL, restored.tabs.first().url)
        assertEquals(listOf(RecentPage(longTitle.take(512), FIRST_PAGE_URL)), restored.recentPages)
        assertNull(restored.currentTab?.url)
        assertEquals("", restored.currentTab?.title)
    }

    @Test
    fun `duplicate page updates do not repack saved tab state`() {
        val saved = SavedStateHandle()
        val vm = createWebViewModel(saved)
        val id = vm.uiState.value.currentTabId
        vm.updatePage(id, FIRST_PAGE_URL, "Title")
        val ids = checkNotNull(saved.get<LongArray>("web-tab-ids"))
        repeat(50) { vm.updatePage(id, FIRST_PAGE_URL, "Title") }
        assertSame(ids, saved.get<LongArray>("web-tab-ids"))
        vm.updatePage(id, FIRST_PAGE_URL, "New title")
        assertEquals(
            "New title",
            createWebViewModel(saved)
                .uiState.value.currentTab
                ?.title,
        )
    }

    @Test
    fun `tabs current selection and recent pages restore from saved state`() {
        val savedStateHandle = SavedStateHandle()
        val viewModel = createWebViewModel(savedStateHandle)
        val firstTabId = viewModel.uiState.value.currentTabId
        viewModel.navigateCurrentTab("example.com")
        viewModel.updatePage(firstTabId, "https://example.com/article", "Article")
        viewModel.createTab("https://media.w3.org")

        val restored = createWebViewModel(savedStateHandle).uiState.value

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

        val restored = createWebViewModel(savedStateHandle).uiState.value

        assertEquals("", restored.currentTab?.title)
    }

    @Test
    fun `media detection failure restores after activity recreation`() =
        runTest(mainDispatcherRule.dispatcher) {
            val savedStateHandle = SavedStateHandle()
            val viewModel = createWebViewModel(savedStateHandle)
            viewModel.applyInitialUrl("https://example.com")

            viewModel.scanCurrentTab()
            advanceUntilIdle()

            val restored = createWebViewModel(savedStateHandle).uiState.value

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
}
