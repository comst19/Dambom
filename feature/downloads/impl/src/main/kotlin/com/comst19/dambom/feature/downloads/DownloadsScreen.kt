package com.comst19.dambom.feature.downloads

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.comst19.dambom.core.common.ui.AppScreen
import com.comst19.dambom.core.designsystem.DambomTheme
import com.comst19.dambom.core.designsystem.FormFactorPreviews
import com.comst19.dambom.core.designsystem.previewNoOp
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.model.NetworkAccessState
import com.comst19.dambom.core.domain.model.NetworkConnection
import com.comst19.dambom.feature.downloads.component.DownloadQueueActions
import com.comst19.dambom.feature.downloads.component.DownloadTaskActions
import com.comst19.dambom.feature.downloads.component.DownloadsActions
import com.comst19.dambom.feature.downloads.component.DownloadsContent
import com.comst19.dambom.feature.downloads.component.DownloadsNavigationActions
import com.comst19.dambom.feature.downloads.contract.DownloadsSnapshot
import com.comst19.dambom.feature.downloads.contract.DownloadsUiState
import com.comst19.dambom.feature.downloads.contract.DownloadsViewMode
import kotlinx.collections.immutable.persistentListOf

@Composable
internal fun DownloadsRoute(
    networkAccess: NetworkAccessState,
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val actions =
        remember(viewModel) {
            DownloadsActions(
                navigation =
                    DownloadsNavigationActions(
                        onBack = viewModel::goBack,
                        onOpenLibrary = viewModel::openLibrary,
                        onViewModeChange = viewModel::setViewMode,
                    ),
                task =
                    DownloadTaskActions(
                        onPause = viewModel::pause,
                        onResume = viewModel::resume,
                        onCancel = viewModel::cancel,
                        onRetry = viewModel::retry,
                    ),
                queue =
                    DownloadQueueActions(
                        onPauseAll = viewModel::pauseAll,
                        onResumeAll = viewModel::resumeAll,
                    ),
            )
        }
    DownloadsScreen(uiState, networkAccess.canDownload, actions)
}

@Composable
internal fun DownloadsScreen(
    uiState: DownloadsUiState,
    canDownload: Boolean,
    actions: DownloadsActions,
) {
    AppScreen(
        topBar = {
            DownloadsTopBar(uiState.queue.tasks.isNotEmpty(), uiState.viewMode, actions.navigation)
        },
    ) { innerPadding ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            DownloadsContent(
                uiState = uiState,
                canDownload = canDownload,
                actions = actions,
            )
        }
    }
}

@FormFactorPreviews
@Composable
private fun DownloadsScreenPreview() {
    DambomTheme {
        DownloadsScreen(
            uiState =
                DownloadsUiState(
                    queue =
                        DownloadsSnapshot(
                            persistentListOf(
                                previewTask("1", DownloadStatus.DOWNLOADING, 0.62f),
                                previewTask("2", DownloadStatus.QUEUED, 0f),
                                previewTask("3", DownloadStatus.PAUSED, 0.2f),
                            ),
                        ),
                ),
            canDownload = NetworkAccessState(NetworkConnection.UNMETERED).canDownload,
            actions =
                DownloadsActions(
                    navigation =
                        DownloadsNavigationActions(
                            onBack = ::previewNoOp,
                            onOpenLibrary = ::previewNoOp,
                            onViewModeChange = ::previewNoOp,
                        ),
                    task =
                        DownloadTaskActions(
                            onPause = ::previewNoOp,
                            onResume = ::previewNoOp,
                            onCancel = ::previewNoOp,
                            onRetry = ::previewNoOp,
                        ),
                    queue =
                        DownloadQueueActions(
                            onPauseAll = ::previewNoOp,
                            onResumeAll = ::previewNoOp,
                        ),
                ),
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun DownloadsTopBar(
    hasTasks: Boolean,
    viewMode: DownloadsViewMode,
    actions: DownloadsNavigationActions,
) {
    TopAppBar(
        title = { Text(stringResource(R.string.downloads_title)) },
        navigationIcon = {
            IconButton(onClick = actions.onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.downloads_back),
                )
            }
        },
        actions = {
            if (hasTasks) {
                val isGrid = viewMode == DownloadsViewMode.GRID
                IconButton(
                    onClick = {
                        actions.onViewModeChange(
                            if (isGrid) {
                                DownloadsViewMode.LIST
                            } else {
                                DownloadsViewMode.GRID
                            },
                        )
                    },
                ) {
                    Icon(
                        imageVector =
                            if (isGrid) {
                                Icons.AutoMirrored.Outlined.ViewList
                            } else {
                                Icons.Outlined.GridView
                            },
                        contentDescription =
                            stringResource(
                                if (isGrid) {
                                    R.string.downloads_view_as_list
                                } else {
                                    R.string.downloads_view_as_grid
                                },
                            ),
                    )
                }
            }
        },
    )
}

private fun previewTask(
    id: String,
    status: DownloadStatus,
    progress: Float,
) = DownloadTask(
    id = id,
    url = "https://example.com/$id.mp4",
    sourcePageUrl = "https://example.com",
    title = "여행 영상 $id",
    mimeType = "video/mp4",
    expectedBytes = 100_000_000L,
    downloadedBytes = (100_000_000L * progress).toLong(),
    quality = "원본",
    status = status,
    failureReason = null,
    localFileName = null,
    createdAtMillis = 1L,
    updatedAtMillis = 1L,
)
