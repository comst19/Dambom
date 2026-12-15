package com.comst19.dambom.core.domain.repository

import com.comst19.dambom.core.domain.model.DownloadTask

interface DeviceVideoExporter {
    suspend fun exportToConfiguredLocation(
        task: DownloadTask,
        treeUri: String?,
    )

    suspend fun hasPersistedTreePermission(treeUri: String): Boolean
}
