package com.comst19.dambom.feature.downloads

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.comst19.dambom.core.common.ui.AppEvent
import com.comst19.dambom.core.common.ui.AppEventBus
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.common.util.suspendRunCatching
import com.comst19.dambom.core.coroutine.DefaultDispatcher
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.repository.DownloadRepository
import com.comst19.dambom.core.navigation.NavigationDispatcher
import com.comst19.dambom.core.navigation.NavigationEvent
import com.comst19.dambom.feature.downloads.contract.DownloadsSnapshot
import com.comst19.dambom.feature.downloads.contract.DownloadsUiState
import com.comst19.dambom.feature.downloads.contract.DownloadsViewMode
import com.comst19.dambom.feature.library.api.LibraryKey
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
internal class DownloadsViewModel
    @Inject
    constructor(
        private val repository: DownloadRepository,
        private val navigation: NavigationDispatcher,
        private val savedStateHandle: SavedStateHandle,
        private val appEventBus: AppEventBus,
        @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val viewMode = savedStateHandle.getStateFlow(VIEW_MODE_KEY, DownloadsViewMode.GRID.name)
        private val queue = combine(repository.downloads, repository.deletionPendingDownloads, ::toDownloadsSnapshot)
        val uiState: StateFlow<DownloadsUiState> =
            combine(queue, viewMode) { snapshot, mode ->
                DownloadsUiState(snapshot, mode.toViewMode())
            }.flowOn(defaultDispatcher).stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = DownloadsUiState(viewMode = viewMode.value.toViewMode()),
            )

        fun setViewMode(mode: DownloadsViewMode) {
            savedStateHandle[VIEW_MODE_KEY] = mode.name
        }

        fun pause(id: String) = launchCommand { repository.pause(id) }

        fun resume(id: String) = launchCommand { repository.resume(id) }

        fun cancel(id: String) = launchCommand { repository.cancel(id) }

        fun retry(id: String) = launchCommand { repository.retry(id) }

        fun pauseAll() = launchCommand(repository::pauseAll)

        fun resumeAll() = launchCommand(repository::resumeAll)

        fun goBack() {
            viewModelScope.launch { navigation.dispatch(NavigationEvent.Back) }
        }

        fun openLibrary() {
            viewModelScope.launch {
                navigation.dispatch(
                    NavigationEvent.NavigateDeepLink(
                        topLevelKey = LibraryKey,
                        backStack = listOf(LibraryKey),
                    ),
                )
            }
        }

        private fun launchCommand(block: suspend () -> Unit) {
            viewModelScope.launch {
                suspendRunCatching(block)
                    .onFailure {
                        appEventBus.send(
                            AppEvent.ShowSnackbar(UiText.Resource(R.string.downloads_command_failed)),
                        )
                    }
            }
        }
    }

private fun String.toViewMode() = DownloadsViewMode.entries.firstOrNull { it.name == this } ?: DownloadsViewMode.GRID

internal fun toDownloadsSnapshot(
    tasks: List<DownloadTask>,
    pending: List<DownloadTask>,
): DownloadsSnapshot {
    val normal = tasks.asSequence().filterNot(DownloadTask::deletePending)
    val retryable = pending.asSequence().filterNot { it.status == DownloadStatus.COMPLETED }
    val visible =
        (normal + retryable)
            .distinctBy(DownloadTask::id)
            .filterNot { it.status == DownloadStatus.COMPLETED }
            .toPersistentList()
    return DownloadsSnapshot(visible)
}

private const val STOP_TIMEOUT_MILLIS = 5_000L
private const val VIEW_MODE_KEY = "downloads-view-mode"
