package com.comst19.dambom.feature.library

import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.common.util.suspendRunCatching
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.repository.DownloadRepository
import com.comst19.dambom.core.domain.repository.SettingsRepository
import com.comst19.dambom.feature.library.file.LibraryFileManager
import kotlinx.coroutines.flow.first

internal val DownloadTask.canExport: Boolean
    get() = !isPrivate && !deletePending && localFilePath != null

internal class LibraryExports(
    private val repository: DownloadRepository,
    private val settings: SettingsRepository,
    private val files: LibraryFileManager,
) {
    suspend fun find(id: String?): DownloadTask? {
        if (id == null) return null
        val task = suspendRunCatching { repository.observeDownload(id).first() }.getOrNull()
        return task?.takeIf(DownloadTask::canExport)
    }

    suspend fun hasPermission(treeUri: String?): Boolean = treeUri == null || files.hasPersistedTreePermission(treeUri)

    suspend fun clearLocation(): UiText.Resource {
        settings.setDownloadLocation(enabled = false, treeUri = null)
        return UiText.Resource(R.string.library_export_location_permission_expired)
    }

    private suspend fun withConfiguredLocation(block: suspend (String?) -> UiText.Resource): UiText.Resource {
        val treeUri = settings.settings.first().downloadTreeUri
        return if (hasPermission(treeUri)) block(treeUri) else clearLocation()
    }

    suspend fun exportConfigured(task: DownloadTask): UiText.Resource =
        withConfiguredLocation { treeUri ->
            val result = suspendRunCatching { files.exportToConfiguredLocation(task, treeUri) }
            when {
                result.isSuccess -> UiText.Resource(R.string.library_export_success)
                !hasPermission(treeUri) -> clearLocation()
                else -> UiText.Resource(R.string.library_export_failure)
            }
        }

    suspend fun exportSelected(
        ids: Set<String>,
        pickedTreeUri: String?,
        onExported: (String) -> Unit,
    ): UiText.Resource =
        if (pickedTreeUri != null) {
            copySelected(ids, onExported) { files.exportToTree(it, pickedTreeUri) }
        } else {
            withConfiguredLocation { treeUri ->
                copySelected(ids, onExported, treeUri) { files.exportToConfiguredLocation(it, treeUri) }
            }
        }

    private suspend fun copySelected(
        ids: Set<String>,
        onExported: (String) -> Unit,
        configuredUri: String? = null,
        copy: suspend (DownloadTask) -> Unit,
    ): UiText.Resource {
        var saved = 0
        var failed = 0
        for (id in ids) {
            val task = find(id) ?: continue
            val result = suspendRunCatching { copy(task) }
            if (result.isSuccess) {
                saved++
                onExported(task.id)
            } else {
                if (!hasPermission(configuredUri)) return clearLocation()
                failed++
            }
        }
        return when {
            saved == 0 -> UiText.Resource(R.string.library_export_failure)
            failed == 0 -> UiText.Resource(R.string.library_export_selected_success, listOf(saved))
            else -> UiText.Resource(R.string.library_export_selected_partial, listOf(saved, failed))
        }
    }
}
