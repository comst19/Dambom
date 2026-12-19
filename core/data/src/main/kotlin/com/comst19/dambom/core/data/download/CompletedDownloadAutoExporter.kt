package com.comst19.dambom.core.data.download

import com.comst19.dambom.core.common.util.suspendRunCatching
import com.comst19.dambom.core.data.mapper.toDomain
import com.comst19.dambom.core.database.download.DownloadTaskEntity
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.repository.DeviceVideoExporter
import com.comst19.dambom.core.domain.repository.SettingsRepository
import kotlinx.coroutines.flow.first
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

internal fun interface DownloadCompletionExporter {
    suspend fun exportIfEnabled(
        task: DownloadTaskEntity,
        completedFile: File,
        downloadedBytes: Long,
    )
}

@Singleton
internal class CompletedDownloadAutoExporter
    @Inject
    constructor(
        private val settingsRepository: SettingsRepository,
        private val exporter: DeviceVideoExporter,
    ) : DownloadCompletionExporter {
        override suspend fun exportIfEnabled(
            task: DownloadTaskEntity,
            completedFile: File,
            downloadedBytes: Long,
        ) {
            val target = resolveTarget(task, completedFile) ?: return
            val completedTask =
                task
                    .copy(
                        downloadedBytes = downloadedBytes,
                        status = DownloadStatus.COMPLETED.name,
                        failureReason = null,
                        localFileName = completedFile.name,
                    ).toDomain(completedFile.path, ignoreExtensionCase = true)
            suspendRunCatching {
                exporter.exportToConfiguredLocation(completedTask, target.treeUri)
            }
        }

        private suspend fun resolveTarget(
            task: DownloadTaskEntity,
            completedFile: File,
        ): AutoExportTarget? {
            if (task.isPrivate || task.deletePending || !completedFile.isFile) return null
            val settings = suspendRunCatching { settingsRepository.settings.first() }.getOrNull()
            val configuredTreeUri = settings?.downloadTreeUri?.takeIf { settings.useConfiguredDownloadLocation }
            val hasTreeAccess =
                configuredTreeUri == null ||
                    suspendRunCatching { exporter.hasPersistedTreePermission(configuredTreeUri) }.getOrDefault(false)
            return if (settings?.autoExportCompletedDownloads == true && hasTreeAccess) {
                AutoExportTarget(configuredTreeUri)
            } else {
                null
            }
        }
    }

private data class AutoExportTarget(
    val treeUri: String?,
)
