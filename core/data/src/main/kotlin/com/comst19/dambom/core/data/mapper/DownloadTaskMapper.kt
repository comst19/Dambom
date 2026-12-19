package com.comst19.dambom.core.data.mapper

import com.comst19.dambom.core.database.download.DownloadOverviewRow
import com.comst19.dambom.core.database.download.DownloadStatusRow
import com.comst19.dambom.core.database.download.DownloadTaskEntity
import com.comst19.dambom.core.domain.model.DownloadFailureReason
import com.comst19.dambom.core.domain.model.DownloadOverview
import com.comst19.dambom.core.domain.model.DownloadRequest
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.model.DownloadStatusSnapshot
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.network.header.encodeMediaHeaders
import java.net.URI

internal fun DownloadOverviewRow.toDomain(): DownloadOverview =
    DownloadOverview(activeCount, pausedCount, failedCount, downloadedBytes, totalBytes, hasUnknownSize)

internal fun DownloadStatusRow.toDomain(): DownloadStatusSnapshot =
    DownloadStatusSnapshot(
        id = id,
        title = title,
        status = enumValueOrDefault(status, DownloadStatus.FAILED),
    )

internal fun DownloadRequest.toEntity(now: Long): DownloadTaskEntity =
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

internal fun DownloadTaskEntity.toDomain(
    localFilePath: String?,
    ignoreExtensionCase: Boolean = false,
): DownloadTask =
    DownloadTask(
        id = id,
        url = url,
        sourcePageUrl = sourcePageUrl,
        title = title,
        mimeType = completedMimeType(ignoreExtensionCase),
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

private fun DownloadTaskEntity.completedMimeType(ignoreExtensionCase: Boolean): String? =
    if (
        status == DownloadStatus.COMPLETED.name &&
        localFileName?.endsWith(".mp4", ignoreCase = ignoreExtensionCase) == true
    ) {
        "video/mp4"
    } else {
        mimeType
    }
