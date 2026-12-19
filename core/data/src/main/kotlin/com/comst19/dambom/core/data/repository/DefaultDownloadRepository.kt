package com.comst19.dambom.core.data.repository

import com.comst19.dambom.core.coroutine.IoDispatcher
import com.comst19.dambom.core.data.download.DownloadFileStore
import com.comst19.dambom.core.data.download.DownloadWorkScheduler
import com.comst19.dambom.core.data.download.MovedPrivacyFile
import com.comst19.dambom.core.data.download.PrivacyFileMoveResult
import com.comst19.dambom.core.database.download.DownloadTaskDao
import com.comst19.dambom.core.database.download.DownloadTaskEntity
import com.comst19.dambom.core.domain.model.DownloadFailureReason
import com.comst19.dambom.core.domain.model.DownloadOverview
import com.comst19.dambom.core.domain.model.DownloadRequest
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.model.DownloadStatusSnapshot
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.model.EnqueueDownloadsResult
import com.comst19.dambom.core.domain.model.PrivateVideoSession
import com.comst19.dambom.core.domain.repository.DownloadRepository
import com.comst19.dambom.core.network.header.encodeMediaHeaders
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URI
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@Suppress("TooManyFunctions")
class DefaultDownloadRepository
    @Inject
    internal constructor(
        private val dao: DownloadTaskDao,
        private val scheduler: DownloadWorkScheduler,
        private val fileStore: DownloadFileStore,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
        private val privateVideoSession: PrivateVideoSession,
    ) : DownloadRepository {
        private val deletionMutex = Mutex()
        private val storageVersion = MutableStateFlow(0L)

        override val overview: Flow<DownloadOverview> =
            dao
                .observeOverview()
                .distinctUntilChanged()
                .map { row ->
                    DownloadOverview(
                        row.activeCount,
                        row.pausedCount,
                        row.failedCount,
                        row.downloadedBytes,
                        row.totalBytes,
                        row.hasUnknownSize,
                    )
                }.flowOn(ioDispatcher)

        override val statuses: Flow<List<DownloadStatusSnapshot>> =
            dao
                .observeStatuses()
                .distinctUntilChanged()
                .map { rows ->
                    rows.map { row ->
                        DownloadStatusSnapshot(
                            id = row.id,
                            title = row.title,
                            status = enumValueOrDefault(row.status, DownloadStatus.FAILED),
                        )
                    }
                }.flowOn(ioDispatcher)

        override val downloads: Flow<List<DownloadTask>> =
            combine(
                dao.observeAll(),
                storageVersion,
            ) { entities, _ ->
                entities.filter { !it.deletePending && !it.isPrivate }.map(::toDownloadTask)
            }.distinctUntilChanged().flowOn(ioDispatcher)

        override fun observeDownload(id: String): Flow<DownloadTask?> =
            combine(
                dao.observeById(id).distinctUntilChanged(),
                privateVideoSession.isUnlocked,
                storageVersion,
            ) { entity, unlocked, _ ->
                entity?.takeIf { !it.isPrivate || unlocked }?.let(::toDownloadTask)
            }.distinctUntilChanged().flowOn(ioDispatcher)

        override val completedDownloads: Flow<List<DownloadTask>> =
            combine(
                dao.observeCompleted().distinctUntilChanged(),
                storageVersion,
            ) { entities, _ ->
                entities.filterNot(DownloadTaskEntity::isPrivate).map(::toDownloadTask)
            }.distinctUntilChanged().flowOn(ioDispatcher)

        override val deletionPendingDownloads: Flow<List<DownloadTask>> =
            combine(
                dao.observePendingDeletions().distinctUntilChanged(),
                storageVersion,
            ) { entities, _ ->
                entities.filterNot(DownloadTaskEntity::isPrivate).map(::toDownloadTask)
            }.distinctUntilChanged().flowOn(ioDispatcher)

        override val privateCompletedDownloads: Flow<List<DownloadTask>> =
            combine(
                dao.observeCompleted(),
                dao.observePendingDeletions(),
                privateVideoSession.isUnlocked,
                storageVersion,
            ) { completed, pending, unlocked, _ ->
                if (unlocked) {
                    (completed + pending)
                        .filter { it.isPrivate && it.status == DownloadStatus.COMPLETED.name }
                        .distinctBy(DownloadTaskEntity::id)
                        .map(::toDownloadTask)
                } else {
                    emptyList()
                }
            }.distinctUntilChanged().flowOn(ioDispatcher)

        override suspend fun setPrivate(
            ids: Set<String>,
            isPrivate: Boolean,
        ) = withContext(ioDispatcher) {
            check(privateVideoSession.isUnlocked.value) { "Private library is locked" }
            deletionMutex.withLock {
                val movedFiles = mutableListOf<MovedPrivacyFile>()
                var storageChanged = false
                var committed = false
                try {
                    ids.forEach { id ->
                        val entity = dao.getById(id) ?: return@forEach
                        if (entity.status != DownloadStatus.COMPLETED.name || entity.deletePending) return@forEach
                        val localFileName = entity.localFileName ?: return@forEach
                        if (isPrivate) fileStore.revokeSharing(localFileName)
                        when (
                            val result =
                                fileStore.movePrivacyFiles(
                                    localFileName = localFileName,
                                    toPrivate = isPrivate,
                                    preserveExistingTarget = entity.isPrivate == isPrivate,
                                )
                        ) {
                            is PrivacyFileMoveResult.Moved -> {
                                movedFiles += result.files
                                if (result.changed) storageChanged = true
                            }

                            PrivacyFileMoveResult.MissingVideo,
                            PrivacyFileMoveResult.Failed,
                            -> {
                                throw IOException("Unable to update private video storage")
                            }
                        }
                    }
                    dao.setPrivate(ids, isPrivate)
                    committed = true
                    if (storageChanged) {
                        storageVersion.update { it + 1L }
                    }
                } finally {
                    if (!committed && movedFiles.isNotEmpty()) {
                        withContext(NonCancellable) {
                            fileStore.rollbackPrivacyFiles(movedFiles)
                            storageVersion.update { it + 1L }
                        }
                    }
                }
            }
        }

        override suspend fun enqueue(requests: List<DownloadRequest>): EnqueueDownloadsResult =
            withContext(ioDispatcher) {
                var addedCount = 0
                var duplicateCount = 0
                requests.distinctBy { it.url to it.quality }.forEach { request ->
                    val inserted = insertDownload(request)
                    if (inserted == INSERT_IGNORED) duplicateCount++ else addedCount++
                }
                if (addedCount > 0) {
                    scheduler.schedule()
                } else if (dao.countSchedulable() > 0) {
                    scheduler.ensureScheduled()
                }
                EnqueueDownloadsResult(addedCount, duplicateCount)
            }

        private suspend fun insertDownload(request: DownloadRequest): Long {
            val entity = request.toEntity(System.currentTimeMillis())
            val playlist = request.inlineHls ?: return dao.insert(entity)
            require(playlist.url == request.url)
            val file = fileStore.playlistFile(request.id)
            return if (file.createNewFile()) {
                var inserted = false
                try {
                    file.writeText(playlist.text)
                    dao.insert(entity).also { inserted = it != INSERT_IGNORED }
                } finally {
                    if (!inserted) file.delete()
                }
            } else {
                INSERT_IGNORED
            }
        }

        override suspend fun pause(id: String) {
            dao.pause(id, System.currentTimeMillis())
        }

        override suspend fun resume(id: String) {
            dao.queueAgain(id, System.currentTimeMillis())
            scheduler.schedule()
        }

        override suspend fun rename(
            id: String,
            title: String,
        ) = withContext(ioDispatcher) {
            requireAccessible(id)
            dao.updateTitle(id, title, System.currentTimeMillis())
        }

        override suspend fun delete(id: String) =
            withContext(ioDispatcher) {
                requireAccessible(id)
                deletionMutex.withLock { cleanupDeletion(id, recordIntent = true) }
            }

        override suspend fun toggleFavorite(id: String) =
            withContext(ioDispatcher) {
                requireAccessible(id)
                check(dao.toggleFavorite(id) == 1) { "Video is no longer available" }
            }

        override suspend fun retry(id: String) {
            dao.retry(id, System.currentTimeMillis())
            scheduler.schedule()
        }

        override suspend fun pauseAll() {
            dao.pauseAll(System.currentTimeMillis())
        }

        override suspend fun resumeAll() {
            dao.resumeAll(System.currentTimeMillis())
            scheduler.schedule()
        }

        override suspend fun recoverPendingDownloads() =
            withContext(ioDispatcher) {
                dao.getPendingDeletions().forEach { task ->
                    try {
                        deletionMutex.withLock { cleanupDeletion(task.id, recordIntent = false) }
                    } catch (_: IOException) {
                    }
                }
                val cleanedMoveTemps = deletionMutex.withLock { fileStore.deleteMoveTempFiles() }
                val failedPrivacyIds = mutableListOf<String>()
                dao.getCompleted().forEach { task ->
                    val reconciled = deletionMutex.withLock { reconcileCompletedPrivacyStorage(task.id) }
                    if (!reconciled) failedPrivacyIds += task.id
                }
                if (dao.countSchedulable() > 0) scheduler.ensureScheduled()
                if (!cleanedMoveTemps || failedPrivacyIds.isNotEmpty()) {
                    throw IOException(
                        "Unable to reconcile private video storage for: ${failedPrivacyIds.joinToString()}",
                    )
                }
            }

        private suspend fun reconcileCompletedPrivacyStorage(id: String): Boolean {
            val current =
                dao
                    .getById(id)
                    ?.takeIf {
                        it.status == DownloadStatus.COMPLETED.name &&
                            !it.deletePending &&
                            it.localFileName != null
                    }
                    ?: return true
            val localFileName = requireNotNull(current.localFileName)
            return when (
                val result =
                    fileStore.movePrivacyFiles(
                        localFileName = localFileName,
                        toPrivate = current.isPrivate,
                        preserveExistingTarget = true,
                    )
            ) {
                is PrivacyFileMoveResult.Moved -> {
                    if (result.changed) {
                        if (current.isPrivate) fileStore.revokeSharing(localFileName)
                        storageVersion.update { it + 1L }
                    }
                    true
                }

                PrivacyFileMoveResult.MissingVideo -> {
                    true
                }

                PrivacyFileMoveResult.Failed -> {
                    false
                }
            }
        }

        override suspend fun ensurePendingDownloadsScheduled() =
            withContext(ioDispatcher) {
                if (dao.countSchedulable() > 0) scheduler.ensureScheduled()
            }

        override suspend fun refreshNetworkPolicy() {
            if (dao.countSchedulable() > 0) scheduler.reschedule()
        }

        private suspend fun requireAccessible(id: String) {
            check(dao.getById(id)?.isPrivate != true || privateVideoSession.isUnlocked.value) {
                "Private library is locked"
            }
        }

        private fun toDownloadTask(entity: DownloadTaskEntity): DownloadTask =
            entity.toDomain(localFilePath = fileStore.completedFilePath(entity.localFileName, entity.isPrivate))

        private suspend fun cleanupDeletion(
            id: String,
            recordIntent: Boolean,
        ) {
            val task =
                dao.getById(id)?.let { current ->
                    when {
                        current.deletePending -> current
                        !recordIntent -> null
                        dao.claimForDeletion(id, System.currentTimeMillis()) == 0 -> null
                        else -> dao.getById(id)
                    }
                } ?: return
            val deleted =
                task.localFileName?.let { fileStore.delete(id, it) }
                    ?: fileStore.deleteUnrecordedFiles(id, task.url, task.mimeType)
            if (!deleted) throw IOException("Unable to delete download files")
            if (dao.deleteClaimed(id) == 0) throw IOException("Unable to delete download record")
        }
    }

private fun DownloadRequest.toEntity(now: Long): DownloadTaskEntity =
    DownloadTaskEntity(
        id = id,
        requestHeaders = encodeMediaHeaders(requestHeaders),
        videoHeight = videoHeight,
        url = url,
        sourcePageUrl = sourcePageUrl,
        host = URI(url).host.orEmpty().lowercase(),
        title = title,
        mimeType = mimeType,
        expectedBytes = expectedBytes,
        downloadedBytes = 0L,
        quality = quality,
        status = DownloadStatus.QUEUED.name,
        failureReason = null,
        retryCount = 0,
        deletePending = false,
        localFileName = null,
        createdAtMillis = now,
        updatedAtMillis = now,
    )

private fun DownloadTaskEntity.toDomain(localFilePath: String?): DownloadTask =
    DownloadTask(
        id = id,
        url = url,
        sourcePageUrl = sourcePageUrl,
        title = title,
        mimeType = completedMimeType(),
        expectedBytes = expectedBytes,
        downloadedBytes = downloadedBytes,
        quality = quality,
        status = enumValueOrDefault(status, DownloadStatus.FAILED),
        failureReason = failureReason?.let { enumValueOrDefault(it, DownloadFailureReason.UNKNOWN) },
        localFileName = localFileName,
        localFilePath = localFilePath,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        deletePending = deletePending,
        isFavorite = isFavorite,
        isPrivate = isPrivate,
    )

private inline fun <reified T : Enum<T>> enumValueOrDefault(
    value: String,
    default: T,
): T = enumValues<T>().firstOrNull { it.name == value } ?: default

private const val INSERT_IGNORED = -1L

private fun DownloadTaskEntity.completedMimeType(): String? =
    if (status == DownloadStatus.COMPLETED.name && localFileName?.endsWith(".mp4") == true) {
        "video/mp4"
    } else {
        mimeType
    }
