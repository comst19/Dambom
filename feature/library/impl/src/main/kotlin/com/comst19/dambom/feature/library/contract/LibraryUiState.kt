package com.comst19.dambom.feature.library.contract

import androidx.compose.runtime.Immutable
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.model.LibrarySort
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf

@Immutable
internal data class LibraryUiState(
    val videos: PersistentList<DownloadTask> = persistentListOf(),
    val selectedVideo: DownloadTask? = null,
    val query: String = "",
    val hasVideos: Boolean = false,
    val viewMode: LibraryViewMode = LibraryViewMode.GRID,
    val isSelecting: Boolean = false,
    val selectedIds: PersistentSet<String> = persistentSetOf(),
    val totalBytes: Long = 0L,
    val totalVideoCount: Int = 0,
    val sourceFilter: LibrarySourceFilter = LibrarySourceFilter.ALL,
    val favoritesOnly: Boolean = false,
    val recentlyPlayedOnly: Boolean = false,
    val watchedOnly: Boolean = false,
    val sort: LibrarySort = LibrarySort.RECENT,
    val hasTagFilter: Boolean = false,
    val isPrivateVault: Boolean = false,
) {
    val hiddenSelectedCount: Int
        get() = selectedIds.size - videos.count { it.id in selectedIds }
}

internal enum class LibraryViewMode {
    GRID,
    LIST,
}

internal enum class LibrarySourceFilter {
    ALL,
    X,
    WEB,
}
