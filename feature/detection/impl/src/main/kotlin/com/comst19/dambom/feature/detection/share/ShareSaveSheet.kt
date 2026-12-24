package com.comst19.dambom.feature.detection.share

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.comst19.dambom.core.common.net.DefaultMediaHeaderPolicy
import com.comst19.dambom.core.common.net.MediaHeaderPolicy
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.common.ui.player.MediaPreviewDataSourceFactory
import com.comst19.dambom.core.designsystem.DambomButton
import com.comst19.dambom.core.designsystem.DambomTheme
import com.comst19.dambom.core.designsystem.previewNoOp
import com.comst19.dambom.core.domain.model.NetworkAccessState
import com.comst19.dambom.core.domain.model.ThemeMode
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.feature.detection.R
import com.comst19.dambom.feature.detection.component.DetectionActions
import com.comst19.dambom.feature.detection.component.DetectionCandidateContent
import com.comst19.dambom.feature.detection.component.DetectionPreviewHost
import com.comst19.dambom.feature.detection.component.DetectionQualityOptions
import com.comst19.dambom.feature.detection.component.ProtectedMediaNotice
import com.comst19.dambom.feature.detection.component.displayTitle
import com.comst19.dambom.feature.detection.component.selectedVariantFor
import com.comst19.dambom.feature.detection.contract.DetectionUiState
import com.comst19.dambom.feature.detection.contract.ShareSaveUiState
import com.comst19.dambom.feature.detection.messageRes
import com.comst19.dambom.feature.detection.withFallbackTitles
import kotlinx.coroutines.launch

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun ShareSaveRoute(
    viewModel: ShareSaveViewModel,
    onSaved: (UiText) -> Unit,
    onOpenBrowser: () -> Unit,
    onFinish: () -> Unit,
    previewHost: DetectionPreviewHost = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val networkAccess by viewModel.networkAccess.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val themeMode = settings?.themeMode ?: return
    val fallbackTitle = stringResource(R.string.detection_default_video_title)
    val save = rememberSaveWithNotificationPermission { viewModel.save(fallbackTitle) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    val automaticDownloadPending =
        (uiState as? ShareSaveUiState.Choose)?.content?.automaticDownloadPending == true
    val canDownload = networkAccess?.canDownload == true
    LaunchedEffect(automaticDownloadPending, canDownload) {
        if (automaticDownloadPending && canDownload) {
            viewModel.consumeAutomaticDownload()
            save()
        }
    }
    val savedMessage = (uiState as? ShareSaveUiState.Saved)?.message
    LaunchedEffect(savedMessage) {
        if (savedMessage != null) {
            onSaved(savedMessage)
            sheetState.hideThen(onFinish)
        }
    }

    val darkTheme =
        when (themeMode) {
            ThemeMode.SYSTEM -> isSystemInDarkTheme()
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        }
    DambomTheme(darkTheme = darkTheme) {
        ModalBottomSheet(onDismissRequest = onFinish, sheetState = sheetState) {
            ShareSaveContent(
                uiState = uiState,
                networkAccess = networkAccess,
                onToggleCandidate = viewModel::toggleCandidate,
                onSelectVariant = viewModel::selectVariant,
                onSave = save,
                onOpenBrowser = onOpenBrowser,
                onClose = { scope.launch { sheetState.hideThen(onFinish) } },
                previewDataSourceFactory = previewHost.previewDataSourceFactory,
                headerPolicy = previewHost.headerPolicy,
            )
        }
    }
}

@Composable
private fun rememberSaveWithNotificationPermission(onSave: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onSave() }
    return {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            onSave()
        } else {
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private suspend fun SheetState.hideThen(onHidden: () -> Unit) {
    try {
        hide()
    } finally {
        onHidden()
    }
}

@Composable
@Suppress("LongParameterList")
internal fun ShareSaveContent(
    uiState: ShareSaveUiState,
    networkAccess: NetworkAccessState?,
    onToggleCandidate: (String) -> Unit,
    onSelectVariant: (String, String) -> Unit,
    onSave: () -> Unit,
    onOpenBrowser: () -> Unit,
    onClose: () -> Unit,
    previewDataSourceFactory: MediaPreviewDataSourceFactory? = null,
    headerPolicy: MediaHeaderPolicy = DefaultMediaHeaderPolicy,
) {
    val content =
        when (uiState) {
            ShareSaveUiState.Loading -> {
                ShareSaveLoading(isOffline = networkAccess?.canUseInternet == false)
                return
            }

            is ShareSaveUiState.Failed -> {
                ShareSaveFailure(uiState, onOpenBrowser, onClose)
                return
            }

            is ShareSaveUiState.Choose -> {
                uiState.content
            }

            is ShareSaveUiState.Submitting -> {
                uiState.content.copy(isSubmitting = true)
            }

            is ShareSaveUiState.Saved -> {
                uiState.content.copy(isSubmitting = true)
            }
        }
    val fallback = stringResource(R.string.detection_default_video_title)
    val titled = remember(content, fallback) { content.withFallbackTitles(fallback) }
    val access = networkAccess ?: NetworkAccessState()
    if (titled.candidates.size == 1) {
        ShareSaveSingleVideo(titled, access, onSelectVariant, onSave)
    } else {
        DetectionCandidateContent(
            state = titled,
            networkAccess = access,
            onToggleCandidate = onToggleCandidate,
            onSelectVariant = onSelectVariant,
            onDownload = onSave,
            previewDataSourceFactory = previewDataSourceFactory,
            headerPolicy = headerPolicy,
            fillHeight = false,
        )
    }
}

@Composable
private fun ShareSaveSingleVideo(
    content: DetectionUiState.Content,
    networkAccess: NetworkAccessState,
    onSelectVariant: (String, String) -> Unit,
    onSave: () -> Unit,
) {
    val candidate = content.candidates.single()
    Column {
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .selectableGroup()
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = stringResource(R.string.share_save_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            if (content.hasProtectedMedia) ProtectedMediaNotice(Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(16.dp))
            DetectionQualityOptions(
                candidate = candidate,
                selectedVariant = content.selectedVariantFor(candidate),
                title = candidate.displayTitle(index = 1),
                onSelect = { onSelectVariant(candidate.id, it.selectionId) },
            )
        }
        DetectionActions(content, networkAccess, onSave)
    }
}

@Composable
private fun ShareSaveLoading(isOffline: Boolean) {
    ShareSaveMessageColumn {
        if (!isOffline) {
            CircularProgressIndicator()
            Spacer(Modifier.height(8.dp))
        }
        ShareSaveMessage(
            title = if (isOffline) R.string.detection_network_unavailable else R.string.detection_loading,
            descriptions =
                listOf(
                    if (isOffline) {
                        R.string.detection_network_unavailable_description
                    } else {
                        R.string.detection_loading_description
                    },
                ),
        )
    }
}

@Composable
private fun ShareSaveFailure(
    state: ShareSaveUiState.Failed,
    onOpenBrowser: () -> Unit,
    onClose: () -> Unit,
) {
    ShareSaveMessageColumn {
        ShareSaveMessage(
            title =
                if (state.reason?.blocksDownload == true) {
                    R.string.detection_download_unavailable
                } else {
                    R.string.detection_not_found
                },
            descriptions =
                listOfNotNull(
                    state.reason?.messageRes(),
                    R.string.detection_open_web_hint.takeIf { state.canOpenBrowser },
                ),
        )
        Spacer(Modifier.height(8.dp))
        if (state.canOpenBrowser) {
            DambomButton(onClick = onOpenBrowser, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Text(stringResource(R.string.share_save_open_browser))
            }
        }
        TextButton(onClick = onClose) { Text(stringResource(R.string.detection_close_preview)) }
    }
}

@Composable
private fun ShareSaveMessageColumn(content: @Composable () -> Unit) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun ShareSaveMessage(
    title: Int,
    descriptions: List<Int>,
) {
    Text(stringResource(title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    descriptions.forEach { description ->
        Text(
            stringResource(description),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}

@Preview
@Composable
private fun ShareSaveFailurePreview() {
    DambomTheme {
        ShareSaveContent(
            uiState = ShareSaveUiState.Failed(UnsupportedReason.NO_MEDIA),
            networkAccess = null,
            onToggleCandidate = ::previewNoOp,
            onSelectVariant = ::previewNoOp,
            onSave = ::previewNoOp,
            onOpenBrowser = ::previewNoOp,
            onClose = ::previewNoOp,
        )
    }
}
