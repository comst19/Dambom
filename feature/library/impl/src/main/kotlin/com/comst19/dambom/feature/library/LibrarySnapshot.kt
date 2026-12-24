package com.comst19.dambom.feature.library

import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.model.DownloadTask

internal class LibrarySnapshot(
    tasks: List<DownloadTask>,
    val isPrivateVault: Boolean = false,
) {
    val videos =
        tasks
            .filter { it.deletePending || (it.status == DownloadStatus.COMPLETED && it.localFilePath != null) }
            .sortedWith(compareByDescending(DownloadTask::createdAtMillis).thenBy(DownloadTask::id))
    val ids = videos.mapTo(hashSetOf(), DownloadTask::id)
    val totalBytes = videos.sumOf { if (it.deletePending) 0L else it.downloadedBytes }
    val totalVideoCount = videos.count { !it.deletePending }
}
