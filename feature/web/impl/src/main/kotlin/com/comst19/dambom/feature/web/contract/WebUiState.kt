package com.comst19.dambom.feature.web.contract

import androidx.compose.runtime.Immutable
import com.comst19.dambom.core.domain.model.UnsupportedReason
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf

@Immutable
internal data class WebUiState(
    val tabs: PersistentList<WebTab> = persistentListOf(WebTab(id = 1L)),
    val currentTabId: Long = 1L,
    val recentPages: PersistentList<RecentPage> = persistentListOf(),
) {
    val currentTab: WebTab?
        get() = tabs.firstOrNull { it.id == currentTabId }

    val canCreateTab: Boolean
        get() = tabs.size < MAX_WEB_TABS
}

@Immutable
internal data class WebNavigationRequest(
    val id: Long,
    val url: String,
)

@Immutable
internal data class WebTab(
    val id: Long,
    val title: String = "",
    val url: String? = null,
    val detectionState: WebDetectionState = WebDetectionState.Idle,
    val navigationRequest: WebNavigationRequest? = null,
)

@Immutable
internal data class WebHistoryState(
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
)

@Immutable
internal data class RecentPage(
    val title: String,
    val url: String,
)

@Immutable
internal sealed interface WebDetectionState {
    data object Idle : WebDetectionState

    data object Scanning : WebDetectionState

    data class Found(
        val count: Int,
        val hasProtectedMedia: Boolean = false,
        val hasUnavailableKey: Boolean = false,
    ) : WebDetectionState

    data class NotFound(
        val reason: UnsupportedReason,
    ) : WebDetectionState
}

internal const val MAX_WEB_TABS = 6
