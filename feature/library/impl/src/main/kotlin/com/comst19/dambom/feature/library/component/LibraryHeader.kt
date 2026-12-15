package com.comst19.dambom.feature.library.component

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.PlaylistAddCheck
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.comst19.dambom.core.designsystem.DambomIconTooltip
import com.comst19.dambom.core.designsystem.DambomPaneToggleButton
import com.comst19.dambom.feature.library.R
import com.comst19.dambom.feature.library.contract.LibraryViewMode

@Composable
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
internal fun LibraryHeader(
    viewMode: LibraryViewMode,
    onViewModeChange: (LibraryViewMode) -> Unit,
    showDetailPaneControl: Boolean,
    isDetailPaneVisible: Boolean,
    onDetailPaneVisibilityChange: (Boolean) -> Unit,
    hasVideos: Boolean,
    isSelecting: Boolean,
    selectedCount: Int,
    onStartSelection: () -> Unit,
    onSelectAll: () -> Unit,
    onDeleteSelected: () -> Unit,
    onClearSelection: () -> Unit,
    isPrivateVault: Boolean = false,
    onVaultClick: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    onChangeSelectedPrivacy: () -> Unit = {},
    onExportSelected: (() -> Unit)? = null,
    isExportingSelection: Boolean = false,
) {
    TopAppBar(
        title = {
            Text(
                text =
                    if (isSelecting) {
                        stringResource(R.string.library_selected_count, selectedCount)
                    } else {
                        stringResource(
                            if (isPrivateVault) R.string.vault_title else R.string.library_title,
                        )
                    },
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        navigationIcon = {
            if (isSelecting) {
                IconButton(onClick = onClearSelection, enabled = !isExportingSelection) {
                    Icon(Icons.Outlined.Close, stringResource(R.string.library_cancel_selection))
                }
            } else {
                onBack?.let { back ->
                    IconButton(onClick = back) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.player_back))
                    }
                }
            }
        },
        actions = {
            if (isSelecting) {
                if (!isPrivateVault && onExportSelected != null) {
                    val exportLabel = stringResource(R.string.library_export_selected)
                    DambomIconTooltip(exportLabel) {
                        IconButton(
                            onClick = onExportSelected,
                            enabled = selectedCount > 0 && !isExportingSelection,
                        ) {
                            Icon(Icons.Outlined.Download, exportLabel)
                        }
                    }
                }
                IconButton(
                    onClick = onChangeSelectedPrivacy,
                    enabled = selectedCount > 0 && !isExportingSelection,
                ) {
                    Icon(
                        if (isPrivateVault) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                        stringResource(if (isPrivateVault) R.string.vault_restore else R.string.vault_move),
                    )
                }
                SelectionActions(
                    selectedCount = selectedCount,
                    isExportingSelection = isExportingSelection,
                    onSelectAll = onSelectAll,
                    onDeleteSelected = onDeleteSelected,
                )
            } else {
                val vaultLabel = stringResource(if (isPrivateVault) R.string.vault_lock else R.string.vault_title)
                DambomIconTooltip(vaultLabel) {
                    IconButton(onClick = onVaultClick) { Icon(Icons.Outlined.Lock, vaultLabel) }
                }
                LibraryViewModeButton(viewMode, onViewModeChange)
                if (showDetailPaneControl && !isPrivateVault) {
                    val label =
                        if (isDetailPaneVisible) R.string.library_hide_details else R.string.library_show_details
                    DambomPaneToggleButton(
                        checked = isDetailPaneVisible,
                        onCheckedChange = onDetailPaneVisibilityChange,
                        actionLabel = stringResource(label),
                    )
                }
                if (hasVideos) {
                    IconButton(onClick = onStartSelection) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.PlaylistAddCheck,
                            contentDescription = stringResource(R.string.library_start_selection),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun SelectionActions(
    selectedCount: Int,
    isExportingSelection: Boolean,
    onSelectAll: () -> Unit,
    onDeleteSelected: () -> Unit,
) {
    IconButton(onClick = onSelectAll, enabled = !isExportingSelection) {
        Icon(Icons.Outlined.SelectAll, stringResource(R.string.library_select_all))
    }
    IconButton(onClick = onDeleteSelected, enabled = selectedCount > 0 && !isExportingSelection) {
        Icon(Icons.Outlined.DeleteOutline, stringResource(R.string.library_delete_selected))
    }
}

@Composable
private fun LibraryViewModeButton(
    viewMode: LibraryViewMode,
    onViewModeChange: (LibraryViewMode) -> Unit,
) {
    val isGrid = viewMode == LibraryViewMode.GRID
    val label = stringResource(if (isGrid) R.string.library_view_as_list else R.string.library_view_as_grid)
    DambomIconTooltip(label) {
        IconButton(onClick = { onViewModeChange(if (isGrid) LibraryViewMode.LIST else LibraryViewMode.GRID) }) {
            Icon(
                imageVector = if (isGrid) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView,
                contentDescription = label,
            )
        }
    }
}
