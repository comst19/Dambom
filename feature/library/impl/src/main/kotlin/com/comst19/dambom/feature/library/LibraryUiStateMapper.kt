package com.comst19.dambom.feature.library

import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.model.LibrarySort
import com.comst19.dambom.core.domain.model.PlaybackHistory
import com.comst19.dambom.feature.library.contract.LibrarySourceFilter
import com.comst19.dambom.feature.library.contract.LibraryUiState
import com.comst19.dambom.feature.library.contract.LibraryViewMode
import kotlinx.collections.immutable.mutate
import kotlinx.collections.immutable.toPersistentList
import java.text.Collator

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
    watchedOnly: Boolean = false,
    sort: LibrarySort = LibrarySort.RECENT,
    playbackHistory: Map<String, PlaybackHistory> = emptyMap(),
): LibraryUiState {
    val savedVideos = tasks.videos
    val trimmedQuery = query.trim()
    val videos =
        savedVideos
            .asSequence()
            .filter { !recentlyPlayedOnly || it.id in playbackHistory }
            .filter { !watchedOnly || playbackHistory[it.id]?.isWatched == true }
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
        if (recentlyPlayedOnly) {
            videos.sortedByDescending { playbackHistory[it.id]?.lastPlayedAtMillis }
        } else {
            videos.sortedByOption(sort)
        }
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
        watchedOnly = watchedOnly,
        sort = sort,
    ).withSelection(tasks, selectedId, viewMode, selection)
}

internal val PlaybackHistory.isWatched: Boolean
    get() = durationMillis > 0L && positionMillis >= durationMillis * WATCHED_RATIO

private fun Sequence<DownloadTask>.sortedByOption(sort: LibrarySort): Sequence<DownloadTask> =
    when (sort) {
        LibrarySort.RECENT -> this
        LibrarySort.LARGEST -> sortedByDescending(DownloadTask::downloadedBytes)
        LibrarySort.NAME -> sortedWith(compareBy(Collator.getInstance(), DownloadTask::title))
    }

private const val WATCHED_RATIO = 0.95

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
