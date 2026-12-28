package com.comst19.dambom.core.domain.model

data class DownloadRequest(
    val id: String,
    val url: String,
    val sourcePageUrl: String,
    val title: String,
    val mimeType: String?,
    val expectedBytes: Long?,
    val quality: String = ORIGINAL_QUALITY,
    val requestHeaders: Map<String, String> = emptyMap(),
    val videoHeight: Int? = null,
    val inlineHls: InlineHls? = null,
)

data class DownloadTask(
    val id: String,
    val url: String,
    val sourcePageUrl: String,
    val title: String,
    val mimeType: String?,
    val expectedBytes: Long?,
    val downloadedBytes: Long,
    val quality: String,
    val status: DownloadStatus,
    val failureReason: DownloadFailureReason?,
    val localFileName: String?,
    val localFilePath: String? = null,
    val createdAtMillis: Long,
    val updatedAtMillis: Long,
    val deletePending: Boolean = false,
    val isFavorite: Boolean = false,
    val isPrivate: Boolean = false,
) {
    val progress: Float
        get() =
            expectedBytes
                ?.takeIf { it > 0L }
                ?.let { (downloadedBytes.toFloat() / it).coerceIn(0f, 1f) }
                ?: 0f
}

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
}

enum class DownloadFailureReason {
    DRM_PROTECTED,
    ACCESS_RESTRICTED,
    UNSUPPORTED_FORMAT,
    NETWORK,
    STORAGE,
    INSUFFICIENT_STORAGE,
    SERVER,
    HLS_KEY_UNAVAILABLE,
    UNKNOWN,
}

data class EnqueueDownloadsResult(
    val addedCount: Int,
    val duplicateCount: Int,
)

const val ORIGINAL_QUALITY = "원본"
