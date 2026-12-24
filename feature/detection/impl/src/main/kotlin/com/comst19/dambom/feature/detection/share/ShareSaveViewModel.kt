package com.comst19.dambom.feature.detection.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.comst19.dambom.core.common.net.MediaHeaderPolicy
import com.comst19.dambom.core.common.net.xPost
import com.comst19.dambom.core.common.url.extractHttpUrl
import com.comst19.dambom.core.common.util.suspendRunCatching
import com.comst19.dambom.core.domain.model.AppSettings
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.NetworkAccessState
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.domain.repository.DownloadRepository
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.core.domain.repository.NetworkMonitor
import com.comst19.dambom.core.domain.repository.SettingsRepository
import com.comst19.dambom.core.navigation.NavigationDispatcher
import com.comst19.dambom.core.navigation.NavigationEvent
import com.comst19.dambom.feature.detection.MediaDownloadUnavailable
import com.comst19.dambom.feature.detection.contract.DetectionUiState
import com.comst19.dambom.feature.detection.contract.ShareSaveUiState
import com.comst19.dambom.feature.detection.feedbackMessage
import com.comst19.dambom.feature.detection.preferredSharedVariant
import com.comst19.dambom.feature.detection.selectedDownloadRequests
import com.comst19.dambom.feature.home.api.HomeKey
import com.comst19.dambom.feature.web.api.WebKey
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.mutate
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
@Suppress("LongParameterList")
internal class ShareSaveViewModel
    @Inject
    constructor(
        private val repository: MediaDetectionRepository,
        private val settingsRepository: SettingsRepository,
        private val downloadRepository: DownloadRepository,
        networkMonitor: NetworkMonitor,
        private val navigation: NavigationDispatcher,
        private val headerPolicy: MediaHeaderPolicy,
    ) : ViewModel() {
        private val mutableUiState = MutableStateFlow<ShareSaveUiState>(ShareSaveUiState.Loading)
        val uiState: StateFlow<ShareSaveUiState> = mutableUiState.asStateFlow()

        /** 저장된 테마를 읽기 전에 다른 테마의 시트가 보이지 않도록 null로 시작합니다. */
        val settings: StateFlow<AppSettings?> =
            settingsRepository.settings.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = null,
            )

        val networkAccess: StateFlow<NetworkAccessState?> =
            combine(networkMonitor.connection, settingsRepository.settings) { connection, settings ->
                NetworkAccessState(connection, settings.wifiOnlyDownloads)
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = null,
            )

        private var requestGeneration = 0
        private var detectionJob: Job? = null
        private var sharedUrl: String? = null

        fun start(sharedText: String?) {
            if (requestGeneration == 0) restart(sharedText)
        }

        /** 시트가 열린 상태에서 다른 링크가 공유되면 이전 요청의 결과를 무시하고 새로 시작합니다. */
        fun restart(sharedText: String?) {
            requestGeneration++
            detectionJob?.cancel()
            val url = sharedText?.let(::extractHttpUrl)
            sharedUrl = url
            if (url == null) {
                mutableUiState.value = ShareSaveUiState.Failed(UnsupportedReason.INVALID_URL)
                return
            }
            mutableUiState.value = ShareSaveUiState.Loading
            detectionJob =
                viewModelScope.launch {
                    networkAccess.first { it?.canUseInternet == true }
                    mutableUiState.value =
                        suspendRunCatching { repository.detect(url).toUiState() }
                            .getOrElse { ShareSaveUiState.Failed(reason = null) }
                }
        }

        private suspend fun MediaDetectionResult.toUiState(): ShareSaveUiState =
            when (this) {
                is MediaDetectionResult.Unsupported -> {
                    ShareSaveUiState.Failed(reason)
                }

                is MediaDetectionResult.Success -> {
                    ShareSaveUiState.Choose(toContent(settingsRepository.settings.first()))
                }
            }

        fun toggleCandidate(id: String) {
            updateChoice { content ->
                content.copy(
                    selectedIds = content.selectedIds.mutate { ids -> if (!ids.add(id)) ids.remove(id) },
                    enqueueFailed = false,
                )
            }
        }

        fun selectVariant(
            candidateId: String,
            selectionId: String,
        ) {
            updateChoice { content ->
                content.copy(selectedVariantUrls = content.selectedVariantUrls.putting(candidateId, selectionId))
            }
        }

        fun consumeAutomaticDownload() {
            updateChoice { it.copy(automaticDownloadPending = false) }
        }

        private fun updateChoice(transform: (DetectionUiState.Content) -> DetectionUiState.Content) {
            mutableUiState.update { state ->
                if (state is ShareSaveUiState.Choose) state.copy(content = transform(state.content)) else state
            }
        }

        fun save(fallbackTitle: String) {
            val url = sharedUrl
            val content = (mutableUiState.value as? ShareSaveUiState.Choose)?.content
            if (url == null || content == null || content.selectedIds.isEmpty()) return
            val generation = requestGeneration
            mutableUiState.value = ShareSaveUiState.Submitting(content)
            viewModelScope.launch {
                val result =
                    suspendRunCatching {
                        val requests = repository.selectedDownloadRequests(content, url, fallbackTitle, headerPolicy)
                        // 대기열 등록 도중 시트를 닫아도 일부만 처리된 상태로 끝나지 않게 합니다.
                        withContext(NonCancellable) { downloadRepository.enqueue(requests) }
                    }.fold(
                        onSuccess = { ShareSaveUiState.Saved(content, it.feedbackMessage) },
                        onFailure = { failure ->
                            val reason = (failure as? MediaDownloadUnavailable)?.reason
                            if (reason?.blocksDownload == true) {
                                ShareSaveUiState.Failed(reason)
                            } else {
                                ShareSaveUiState.Choose(content.copy(enqueueFailed = true))
                            }
                        },
                    )
                if (generation == requestGeneration) mutableUiState.value = result
            }
        }

        /** 메인 앱이 아직 실행되지 않았어도 dispatcher queue에 남아 앱 셸이 준비되면 처리됩니다. */
        suspend fun requestBrowser() {
            val url = sharedUrl ?: return
            navigation.dispatch(NavigationEvent.NavigateTopLevel(HomeKey))
            navigation.dispatch(NavigationEvent.PopTo(HomeKey))
            navigation.dispatch(
                NavigationEvent.Navigate(
                    WebKey(
                        url,
                        sharedLink = true,
                        autoOpenX = url.xPost() != null,
                        requestId = UUID.randomUUID().toString(),
                    ),
                ),
            )
        }
    }

private fun MediaDetectionResult.Success.toContent(settings: AppSettings): DetectionUiState.Content {
    val single = candidates.singleOrNull()
    return DetectionUiState.Content(
        pageTitle = pageTitle,
        hasProtectedMedia = hasProtectedMedia,
        automaticQuality = true,
        automaticDownloadPending = settings.sharedLinkAutoDownload && single != null,
        candidates = candidates.toPersistentList(),
        selectedIds = listOfNotNull(single?.id).toPersistentSet(),
        selectedVariantUrls =
            candidates.associate { it.id to it.preferredSharedVariant(settings).selectionId }.toPersistentMap(),
    )
}

private const val STOP_TIMEOUT_MILLIS = 5_000L
