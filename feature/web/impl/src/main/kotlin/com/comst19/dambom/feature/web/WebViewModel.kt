package com.comst19.dambom.feature.web

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.comst19.dambom.core.common.net.isUnsupportedVideoService
import com.comst19.dambom.core.common.net.xPost
import com.comst19.dambom.core.domain.model.MediaCandidate
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.MediaResourceRequest
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.core.domain.repository.MediaDetectionSnapshots
import com.comst19.dambom.core.navigation.NavigationDispatcher
import com.comst19.dambom.core.navigation.NavigationEvent
import com.comst19.dambom.feature.detection.api.DetectionResultKey
import com.comst19.dambom.feature.web.contract.RecentPage
import com.comst19.dambom.feature.web.contract.WebDetectionState
import com.comst19.dambom.feature.web.contract.WebNavigationRequest
import com.comst19.dambom.feature.web.contract.WebTab
import com.comst19.dambom.feature.web.contract.WebUiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.mutate
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import javax.inject.Inject

@HiltViewModel
internal class WebViewModel
    @Inject
    constructor(
        private val mediaDetectionRepository: MediaDetectionRepository,
        private val navigation: NavigationDispatcher,
        private val savedStateHandle: SavedStateHandle,
        private val snapshots: MediaDetectionSnapshots = MediaDetectionSnapshots(),
    ) : ViewModel() {
        private val mutableUiState = MutableStateFlow(savedStateHandle.restoreWebUiState())
        val uiState: StateFlow<WebUiState> = mutableUiState.asStateFlow()
        private val consumedNavigationRequestIds = mutableMapOf<Long, Long>()
        private val pages = mutableMapOf<Long, WebPageDetection>()
        private val probeSlots = Semaphore(2)
        private var nextTabId =
            savedStateHandle[NEXT_TAB_ID_KEY] ?: (
                (
                    uiState.value.tabs.maxOfOrNull(WebTab::id)
                        ?: 0L
                ) + 1L
            )
        private var initialUrlApplied = savedStateHandle[INITIAL_URL_APPLIED_KEY] ?: false

        private var sharedOriginUrl: String? = savedStateHandle[SHARED_ORIGIN_URL]
        private var pendingXTab: Long?
            get() = savedStateHandle[X_FALLBACK_TAB_ID]
            set(value) {
                savedStateHandle[X_FALLBACK_TAB_ID] = value
            }
        private var openingResult = false
        private var paused = false

        fun onWebPaused() {
            paused = true
        }

        fun onWebResumed() {
            if (!paused) return
            paused = false
            openingResult = false
            openPostMediaIfReady(uiState.value.currentTabId)
        }

        fun applyInitialUrl(
            url: String?,
            sharedLink: Boolean = false,
            autoOpenX: Boolean = false,
        ) {
            if (initialUrlApplied) return
            initialUrlApplied = true
            savedStateHandle[INITIAL_URL_APPLIED_KEY] = true
            val normalizedUrl = url?.normalizeAddress() ?: return
            navigateCurrentTab(normalizedUrl)
            if (autoOpenX && normalizedUrl.xPost() != null) pendingXTab = uiState.value.currentTabId
            if (sharedLink) {
                savedStateHandle[SHARED_ORIGIN_TAB_ID] = uiState.value.currentTabId
                sharedOriginUrl = normalizedUrl
                savedStateHandle[SHARED_ORIGIN_URL] = normalizedUrl.takeIf(String::isSaveableAddress)
            }
        }

        fun createTab(url: String? = null) {
            if (!uiState.value.canCreateTab) return
            val tab = WebTab(id = nextTabId++, url = url?.normalizeAddress())
            updateState { state ->
                state.copy(
                    tabs = state.tabs.mutate { it.add(tab) },
                    currentTabId = tab.id,
                )
            }
        }

        fun selectTab(id: Long) {
            if (uiState.value.tabs.none { it.id == id }) return
            updateState { it.copy(currentTabId = id) }
        }

        fun closeTab(id: Long) {
            if (pendingXTab == id) pendingXTab = null
            clearSharedOrigin(id)
            consumedNavigationRequestIds.remove(id)
            invalidatePage(id)
            updateState { state ->
                if (state.tabs.size == 1) {
                    val emptyTab = WebTab(id = nextTabId++)
                    WebUiState(
                        tabs = persistentListOf(emptyTab),
                        currentTabId = emptyTab.id,
                        recentPages = state.recentPages,
                    )
                } else {
                    val closedIndex = state.tabs.indexOfFirst { it.id == id }
                    val remainingTabs = state.tabs.filterNot { it.id == id }.toPersistentList()
                    val currentTabId =
                        if (state.currentTabId == id) {
                            remainingTabs[closedIndex.coerceAtMost(remainingTabs.lastIndex)].id
                        } else {
                            state.currentTabId
                        }
                    state.copy(tabs = remainingTabs, currentTabId = currentTabId)
                }
            }
        }

        fun navigateCurrentTab(value: String) {
            val url = value.normalizeAddress() ?: return
            if (uiState.value.currentTab?.url != url) onUrlChanged(uiState.value.currentTabId, url)
            invalidatePage(uiState.value.currentTabId)
            updateCurrentTab { tab ->
                val nextRequestId = (tab.navigationRequest?.id ?: 0L) + 1L
                tab.copy(
                    url = url,
                    title = url.hostLabel(),
                    detectionState = WebDetectionState.Idle,
                    navigationRequest = WebNavigationRequest(id = nextRequestId, url = url),
                )
            }
        }

        fun updatePage(
            tabId: Long,
            url: String?,
            title: String?,
        ) {
            val safeUrl = url?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
            val previousUrl =
                uiState.value.tabs
                    .firstOrNull { it.id == tabId }
                    ?.url
            val pageChanged = previousUrl != safeUrl
            if (pageChanged) {
                onUrlChanged(tabId, safeUrl)
                invalidatePage(tabId)
            }
            updateState { state ->
                val index = state.tabs.indexOfFirst { it.id == tabId }
                if (index < 0) return@updateState state
                val previousTab = state.tabs[index]
                val updatedTab =
                    previousTab.copy(
                        url = safeUrl,
                        title = title?.takeIf(String::isNotBlank) ?: safeUrl.hostLabel(),
                        detectionState = if (pageChanged) WebDetectionState.Idle else previousTab.detectionState,
                    )
                val recent = RecentPage(updatedTab.title, safeUrl)
                if (updatedTab == previousTab && state.recentPages.firstOrNull() == recent) return@updateState state
                val tabs = if (updatedTab == previousTab) state.tabs else state.tabs.replacingAt(index, updatedTab)
                val recentPages =
                    (
                        listOf(recent) +
                            state.recentPages.filterNot { it.url == safeUrl }.take(MAX_RECENT_PAGES - 1)
                    ).toPersistentList()
                state.copy(tabs = tabs, recentPages = recentPages)
            }
        }

        fun onPageStarted(
            tabId: Long,
            url: String?,
            title: String?,
            generation: Long,
        ) {
            if (uiState.value.tabs.none { it.id == tabId }) return
            invalidatePage(tabId)
            updatePage(tabId, url, title)
            val blocked = url?.isUnsupportedVideoService() == true
            pages[tabId] = WebPageDetection(generation, blocked)
            updateCurrentTabIf(tabId) {
                val state =
                    if (blocked) {
                        WebDetectionState.NotFound(UnsupportedReason.UNSUPPORTED_SERVICE)
                    } else {
                        WebDetectionState.Idle
                    }
                it.copy(detectionState = state)
            }
        }

        fun onPageFinished(
            tabId: Long,
            url: String?,
            title: String?,
            generation: Long,
        ) {
            val safeUrl = url?.takeIf { it.startsWith("http://") || it.startsWith("https://") } ?: return
            val page = activePage(tabId, generation) ?: return
            if (uiState.value.tabs
                    .firstOrNull { it.id == tabId }
                    ?.url != safeUrl
            ) {
                return
            }
            updatePage(tabId, safeUrl, title)
            if (safeUrl.hasVideoExtension()) {
                onMediaRequest(tabId, generation, safeUrl)
            } else if (page.shouldScanAutomatically()) {
                scanTab(tabId, automatic = true)
            }
        }

        fun scanCurrentTab() {
            scanTab(uiState.value.currentTabId, automatic = false)
        }

        private fun scanTab(
            tabId: Long,
            automatic: Boolean,
        ) {
            val url =
                uiState.value.tabs
                    .firstOrNull { it.id == tabId }
                    ?.url ?: return
            val page = pages.getOrPut(tabId) { WebPageDetection(generation = null) }
            if (page.blocked) return
            page.scan?.cancel()
            if (!automatic) updateCurrentTabIf(tabId) { it.copy(detectionState = WebDetectionState.Scanning) }
            page.scan =
                viewModelScope.launch {
                    val result = mediaDetectionRepository.detectWebPage(url)
                    ensureActive()
                    val currentTab = uiState.value.tabs.firstOrNull { it.id == tabId }
                    if (pages[tabId] !== page || currentTab?.url != url) return@launch
                    val detection = page.applyScan(url, result, automatic)
                    if (detection != null) updateCurrentTabIf(tabId) { it.copy(detectionState = detection) }
                    if (tabId == pendingXTab && !page.postMedia.blocked && result is MediaDetectionResult.Success) {
                        val keys = result.candidates.mapTo(mutableSetOf()) { it.url.detectedVideoKey() }
                        page.postMedia = XPostMedia(keys)
                        openPostMediaIfReady(tabId, result.pageTitle)
                    }
                }
        }

        fun onXPostMedia(
            tabId: Long,
            generation: Long,
            media: XPostMedia,
        ) {
            if (pendingXTab != tabId) return
            val page = activePage(tabId, generation) ?: return
            page.postMedia = media
            openPostMediaIfReady(tabId)
        }

        private fun openPostMediaIfReady(
            tabId: Long,
            pageTitle: String? = null,
        ) {
            val page = pages[tabId]
            if (pendingXTab != tabId || paused || page?.postMedia?.canOpen != true) return
            val tab = uiState.value.currentTab?.takeIf { it.id == tabId } ?: return
            val matching = page.media.candidates.filter { it.url.detectedVideoKey() in page.postMedia.keys }
            openResult(tab, matching, pageTitle ?: tab.title)
        }

        fun openDetectedMedia() {
            val tab = uiState.value.currentTab ?: return
            openResult(tab, pages[tab.id]?.media?.candidates.orEmpty(), tab.title)
        }

        private fun openResult(
            tab: WebTab,
            candidates: List<MediaCandidate>,
            pageTitle: String,
        ) {
            val url = tab.url ?: return
            if (openingResult || tab.detectionState !is WebDetectionState.Found || candidates.isEmpty()) return
            if (pendingXTab == tab.id) {
                pendingXTab = null
                openingResult = true
            }
            val hasProtectedMedia = pages[tab.id]?.media?.hasProtectedMedia == true
            val snapshotId = snapshots.save(url, MediaDetectionResult.Success(pageTitle, candidates, hasProtectedMedia))
            val sharedLink =
                savedStateHandle.get<Long>(SHARED_ORIGIN_TAB_ID) == tab.id &&
                    sharedOriginUrl == url
            viewModelScope.launch {
                navigation.dispatch(
                    NavigationEvent.Navigate(
                        DetectionResultKey(
                            url,
                            snapshotId,
                            sharedLink = sharedLink,
                        ),
                    ),
                )
            }
        }

        fun onMediaRequest(
            tabId: Long,
            generation: Long,
            url: String,
        ) = onMediaRequest(tabId, generation, MediaResourceRequest(url))

        fun onMediaRequest(
            tabId: Long,
            generation: Long,
            request: MediaResourceRequest,
        ) {
            viewModelScope.launch {
                val page = activePage(tabId, generation) ?: return@launch
                if (request.isProtected) {
                    page.media.rejectProtected(request.url)
                    updateCurrentTabIf(tabId) { it.copy(detectionState = page.detectionState()) }
                    return@launch
                }
                if (!request.method.equals("GET", true) || !shouldProbeMedia(request.url)) return@launch
                val tab = uiState.value.tabs.firstOrNull { it.id == tabId } ?: return@launch
                val result = page.probe(request, tab.title, mediaDetectionRepository, probeSlots) ?: return@launch
                if (pages[tabId] !== page) return@launch
                val title =
                    uiState.value.tabs
                        .firstOrNull { it.id == tabId }
                        ?.title
                        .orEmpty()
                val detection = page.applyProbe(request.url, title, result) ?: return@launch
                updateCurrentTabIf(tabId) { it.copy(detectionState = detection) }
                if (result is MediaDetectionResult.Success) openPostMediaIfReady(tabId)
            }
        }

        fun consumedNavigationRequestId(tabId: Long): Long = consumedNavigationRequestIds[tabId] ?: 0L

        fun markNavigationRequestConsumed(
            tabId: Long,
            requestId: Long,
        ) {
            consumedNavigationRequestIds[tabId] = requestId
        }

        fun goBack() {
            viewModelScope.launch { navigation.dispatch(NavigationEvent.Back) }
        }

        private fun updateCurrentTab(transform: (WebTab) -> WebTab) {
            val currentTabId = uiState.value.currentTabId
            updateCurrentTabIf(currentTabId, transform)
        }

        private fun updateCurrentTabIf(
            tabId: Long,
            transform: (WebTab) -> WebTab,
        ) {
            updateState { state ->
                val index = state.tabs.indexOfFirst { it.id == tabId }
                if (index < 0) return@updateState state
                val previousTab = state.tabs[index]
                val updatedTab = transform(previousTab)
                if (updatedTab == previousTab) state else state.copy(tabs = state.tabs.replacingAt(index, updatedTab))
            }
        }

        private fun activePage(
            tabId: Long,
            generation: Long,
        ): WebPageDetection? = pages[tabId]?.takeIf { !it.blocked && it.generation == generation }

        private fun onUrlChanged(
            tabId: Long,
            url: String,
        ) {
            if (pendingXTab == tabId) {
                val previous =
                    uiState.value.tabs
                        .firstOrNull { it.id == tabId }
                        ?.url
                        ?.xPost()
                if (previous == null || previous.statusId != url.xPost()?.statusId) pendingXTab = null
            }
            clearSharedOrigin(tabId)
        }

        private fun clearSharedOrigin(tabId: Long) {
            if (savedStateHandle.get<Long>(SHARED_ORIGIN_TAB_ID) != tabId) return
            savedStateHandle.remove<Long>(SHARED_ORIGIN_TAB_ID)
            sharedOriginUrl = null
            savedStateHandle.remove<String>(SHARED_ORIGIN_URL)
        }

        private fun invalidatePage(tabId: Long) {
            pages.remove(tabId)?.cancel()
        }

        private fun updateState(transform: (WebUiState) -> WebUiState) {
            val previous = uiState.value
            mutableUiState.update(transform)
            val current = uiState.value
            if (current !== previous) savedStateHandle.persist(current, nextTabId)
        }
    }

internal data class XPostMedia(
    val keys: Set<String> = emptySet(),
    val blocked: Boolean = false,
) {
    val canOpen: Boolean get() = !blocked && keys.isNotEmpty()
}

private const val MAX_RECENT_PAGES = 8
private const val NEXT_TAB_ID_KEY = "web-next-tab-id"
private const val INITIAL_URL_APPLIED_KEY = "web-initial-url-applied"

private const val X_FALLBACK_TAB_ID = "xFallbackTabId"
private const val SHARED_ORIGIN_TAB_ID = "sharedOriginTabId"
private const val SHARED_ORIGIN_URL = "sharedOriginUrl"
