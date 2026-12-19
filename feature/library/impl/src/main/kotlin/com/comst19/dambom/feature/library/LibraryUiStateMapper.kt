package com.comst19.dambom.feature.library

import com.comst19.dambom.core.domain.model.PlaybackHistory
import com.comst19.dambom.feature.library.contract.LibrarySourceFilter
import com.comst19.dambom.feature.library.contract.LibraryUiState
import com.comst19.dambom.feature.library.contract.LibraryViewMode
import kotlinx.collections.immutable.mutate
import kotlinx.collections.immutable.toPersistentList

@Suppress("LongParameterList")
internal fun toLibraryUiState(
    tasks: LibrarySnapshot,
    selectedId: String?,
    query: String = "",
    viewMode: LibraryViewMode = LibraryViewMode.GRID,
    sourceFilter: LibrarySourceFilter = LibrarySourceFilter.ALL,
    selection: LibrarySelectionState = LibrarySelectionState(),
    favoritesOnly: Boolean = false,
    recentlyPlayedOnly: Boolean = false,
    playbackHistory: Map<String, PlaybackHistory> = emptyMap(),
): LibraryUiState {
    val savedVideos = tasks.videos
    val trimmedQuery = query.trim()
    val videos =
        savedVideos
            .asSequence()
            .filter { !recentlyPlayedOnly || it.id in playbackHistory }
            .filter { !favoritesOnly || it.isFavorite }
            .filter { trimmedQuery.isEmpty() || it.title.contains(trimmedQuery, ignoreCase = true) }
            .filter {
                when (sourceFilter) {
                    LibrarySourceFilter.ALL -> true
                    LibrarySourceFilter.X -> videoSourcePresentation(it.sourcePageUrl).kind == VideoSourceKind.X
                    LibrarySourceFilter.WEB -> videoSourcePresentation(it.sourcePageUrl).kind == VideoSourceKind.WEBSITE
                }
            }
    val ordered =
        if (recentlyPlayedOnly) videos.sortedByDescending { playbackHistory[it.id]?.lastPlayedAtMillis } else videos
    return LibraryUiState(
        videos = ordered.toPersistentList(),
        query = query,
        hasVideos = savedVideos.isNotEmpty(),
        isPrivateVault = tasks.isPrivateVault,
        totalBytes = tasks.totalBytes,
        totalVideoCount = tasks.totalVideoCount,
        sourceFilter = sourceFilter,
        favoritesOnly = favoritesOnly,
        recentlyPlayedOnly = recentlyPlayedOnly,
    ).withSelection(tasks, selectedId, viewMode, selection)
}

internal fun LibraryUiState.withSelection(
    tasks: LibrarySnapshot,
    selectedId: String?,
    viewMode: LibraryViewMode,
    selection: LibrarySelectionState,
): LibraryUiState =
    copy(
        selectedVideo = selectedId?.let { id -> tasks.videos.firstOrNull { it.id == id } },
        viewMode = viewMode,
        isSelecting = selection.isActive,
        selectedIds = selection.selectedIds.mutate { it.retainAll(tasks.ids) },
    )
