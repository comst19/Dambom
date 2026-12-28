package com.comst19.dambom.feature.detection.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.comst19.dambom.core.common.net.DefaultMediaHeaderPolicy
import com.comst19.dambom.core.common.net.MediaHeaderPolicy
import com.comst19.dambom.core.common.ui.player.MediaPreviewDataSourceFactory
import com.comst19.dambom.core.designsystem.DambomButton
import com.comst19.dambom.core.domain.model.MediaCandidate
import com.comst19.dambom.core.domain.model.NetworkAccessState
import com.comst19.dambom.core.domain.model.NetworkRestriction
import com.comst19.dambom.feature.detection.R
import com.comst19.dambom.feature.detection.contract.DetectionUiState

@Composable
@Suppress("LongParameterList")
internal fun DetectionCandidateContent(
    state: DetectionUiState.Content,
    networkAccess: NetworkAccessState,
    onToggleCandidate: (String) -> Unit,
    onSelectVariant: (String, String) -> Unit,
    onDownload: () -> Unit,
    previewDataSourceFactory: MediaPreviewDataSourceFactory? = null,
    headerPolicy: MediaHeaderPolicy = DefaultMediaHeaderPolicy,
    fillHeight: Boolean = true,
) {
    var previewCandidate by remember { mutableStateOf<MediaCandidate?>(null) }
    var pendingDownloadQualityIds by remember { mutableStateOf(emptyList<String>()) }
    Column(if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth()) {
        DetectionCandidateGrid(
            state = state,
            modifier = Modifier.weight(1f, fill = fillHeight),
            onToggleCandidate = onToggleCandidate,
            onSelectVariant = onSelectVariant,
            headerPolicy = headerPolicy,
            onPreview = { previewCandidate = it },
        )
        DetectionActions(
            state = state,
            networkAccess = networkAccess,
            onDownload = {
                pendingDownloadQualityIds = state.pendingDownloadQualityIds()
                if (pendingDownloadQualityIds.isEmpty()) onDownload()
            },
        )
    }
    previewCandidate?.let { candidate ->
        CandidatePreviewDialog(
            candidate = candidate,
            onDismiss = { previewCandidate = null },
            previewDataSourceFactory = previewDataSourceFactory,
        )
    }
    DetectionPendingQualitySheet(
        state = state,
        pendingIds = pendingDownloadQualityIds,
        onDismiss = { pendingDownloadQualityIds = emptyList() },
        onSelect = { candidateId, selectionId ->
            onSelectVariant(candidateId, selectionId)
            pendingDownloadQualityIds = pendingDownloadQualityIds.drop(1)
            if (pendingDownloadQualityIds.isEmpty()) onDownload()
        },
    )
}

@Composable
@Suppress("LongParameterList")
private fun DetectionCandidateGrid(
    state: DetectionUiState.Content,
    modifier: Modifier,
    onToggleCandidate: (String) -> Unit,
    onSelectVariant: (String, String) -> Unit,
    headerPolicy: MediaHeaderPolicy,
    onPreview: (MediaCandidate) -> Unit,
) {
    val gridState = rememberLazyGridState()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(MIN_CANDIDATE_WIDTH),
        modifier = modifier,
        state = gridState,
        contentPadding = PaddingValues(start = SCREEN_HORIZONTAL_PADDING, end = SCREEN_HORIZONTAL_PADDING, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            DetectionCandidateHeader(state, onToggleCandidate)
        }
        itemsIndexed(
            items = state.candidates,
            key = { _, candidate -> candidate.id },
            contentType = { _, _ -> CANDIDATE_CONTENT_TYPE },
        ) { index, candidate ->
            val selectedVariant = state.selectedVariantFor(candidate)
            val previewTitle = candidate.displayTitle(index + 1)
            DetectionCandidateItem(
                candidate = candidate,
                selectedVariant = selectedVariant,
                index = index + 1,
                selected = candidate.id in state.selectedIds,
                onClick = { onToggleCandidate(candidate.id) },
                onSelectVariant = { onSelectVariant(candidate.id, it) },
                onPreview = {
                    onPreview(
                        candidate.copy(
                            url = selectedVariant.url,
                            title = previewTitle,
                            mimeType = selectedVariant.mimeType,
                            videoHeight = selectedVariant.videoHeight,
                            requestHeaders =
                                headerPolicy.resolveVariantHeaders(
                                    candidateUrl = candidate.url,
                                    candidateHeaders = candidate.requestHeaders,
                                    variantUrl = selectedVariant.url,
                                    variantHeaders = selectedVariant.requestHeaders,
                                ),
                        ),
                    )
                },
            )
        }
    }
}

@Composable
private fun DetectionCandidateHeader(
    state: DetectionUiState.Content,
    onToggleCandidate: (String) -> Unit,
) {
    Column(
        modifier = Modifier.padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = state.pageTitle,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            stringResource(R.string.detection_found_count, state.candidates.size),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (state.hasProtectedMedia) ProtectedMediaNotice()
        if (state.candidates.size > 1) {
            Text(
                stringResource(R.string.detection_choose_videos),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            DetectionSelectAll(state, onToggleCandidate)
        }
    }
}

@Composable
private fun DetectionPendingQualitySheet(
    state: DetectionUiState.Content,
    pendingIds: List<String>,
    onDismiss: () -> Unit,
    onSelect: (String, String) -> Unit,
) {
    val candidate = pendingIds.firstOrNull()?.let { id -> state.candidates.firstOrNull { it.id == id } } ?: return
    DetectionQualitySheet(
        candidate = candidate,
        selectedVariant = state.selectedVariantFor(candidate),
        title = candidate.displayTitle(state.candidates.indexOf(candidate) + 1),
        onDismiss = onDismiss,
        onSelect = { variant -> onSelect(candidate.id, variant.selectionId) },
    )
}

internal fun DetectionUiState.Content.selectedVariantFor(candidate: MediaCandidate) =
    candidate.downloadVariants.firstOrNull {
        it.selectionId == selectedVariantUrls[candidate.id]
    } ?: candidate.downloadVariants.first()

private fun DetectionUiState.Content.pendingDownloadQualityIds(): List<String> =
    candidates
        .filter { candidate ->
            !automaticQuality &&
                candidate.id in selectedIds &&
                candidate.downloadVariants.size > 1
        }.map(MediaCandidate::id)

@Composable
private fun DetectionSelectAll(
    state: DetectionUiState.Content,
    onToggleCandidate: (String) -> Unit,
) {
    val selection =
        when (state.selectedIds.size) {
            0 -> ToggleableState.Off
            state.candidates.size -> ToggleableState.On
            else -> ToggleableState.Indeterminate
        }
    Row(
        modifier =
            Modifier.fillMaxWidth().heightIn(min = 48.dp).triStateToggleable(
                state = selection,
                role = Role.Checkbox,
                onClick = {
                    val deselect = selection == ToggleableState.On
                    state.candidates
                        .filter { (it.id in state.selectedIds) == deselect }
                        .forEach { onToggleCandidate(it.id) }
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TriStateCheckbox(state = selection, onClick = null)
        Text(stringResource(R.string.detection_select_all), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun DetectionActions(
    state: DetectionUiState.Content,
    networkAccess: NetworkAccessState,
    onDownload: () -> Unit,
) {
    Column(Modifier.padding(horizontal = SCREEN_HORIZONTAL_PADDING)) {
        Spacer(Modifier.height(8.dp))
        DambomButton(
            onClick = onDownload,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            enabled = state.selectedIds.isNotEmpty() && !state.isSubmitting && networkAccess.canDownload,
        ) {
            Text(
                text =
                    stringResource(
                        if (state.isSubmitting) R.string.detection_adding_to_queue else R.string.detection_download_selected,
                        state.selectedIds.size,
                    ),
            )
        }
        if (state.enqueueFailed) {
            Text(
                text = stringResource(R.string.detection_enqueue_failed),
                modifier = Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        networkAccess.restriction?.let { restriction ->
            Text(
                text =
                    stringResource(
                        if (restriction == NetworkRestriction.OFFLINE) {
                            R.string.detection_download_offline
                        } else {
                            R.string.detection_download_wifi_required
                        },
                    ),
                modifier = Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}

private val MIN_CANDIDATE_WIDTH = 320.dp
private val SCREEN_HORIZONTAL_PADDING = 16.dp
private const val CANDIDATE_CONTENT_TYPE = "candidate"
