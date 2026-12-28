package com.comst19.dambom.core.domain.model

const val MAX_MEDIA_CANDIDATES = 100
const val MAX_MEDIA_TITLE_LENGTH = 512
const val MAX_MEDIA_URL_LENGTH = 8_192

data class MediaCandidate(
    val id: String,
    val url: String,
    val title: String,
    val mimeType: String?,
    val contentLength: Long?,
    val quality: String = ORIGINAL_QUALITY,
    val thumbnailUrl: String? = null,
    val variants: List<MediaVariant> = emptyList(),
    val requestHeaders: Map<String, String> = emptyMap(),
    val videoHeight: Int? = null,
    val inlineHls: InlineHls? = null,
) {
    val downloadVariants: List<MediaVariant>
        get() =
            variants.ifEmpty {
                listOf(
                    MediaVariant(
                        url = url,
                        mimeType = mimeType,
                        contentLength = contentLength,
                        quality = quality,
                        requestHeaders = requestHeaders,
                        videoHeight = videoHeight,
                    ),
                )
            }
}

data class MediaVariant(
    val url: String,
    val mimeType: String?,
    val contentLength: Long?,
    val quality: String,
    val requestHeaders: Map<String, String> = emptyMap(),
    val videoHeight: Int? = null,
) {
    val selectionId: String get() = videoHeight?.let { "$url#dambom-height=$it" } ?: url
}

sealed interface MediaDetectionResult {
    data class Success(
        val pageTitle: String,
        val candidates: List<MediaCandidate>,
        val hasProtectedMedia: Boolean = false,
    ) : MediaDetectionResult

    data class Unsupported(
        val reason: UnsupportedReason,
    ) : MediaDetectionResult
}

enum class UnsupportedReason {
    INVALID_URL,
    ACCESS_RESTRICTED,
    NO_MEDIA,
    NETWORK_ERROR,
    UNSUPPORTED_FORMAT,
    DRM_PROTECTED,
    UNSUPPORTED_SERVICE,
    HLS_KEY_UNAVAILABLE,
    ;

    val blocksDownload: Boolean
        get() = this == DRM_PROTECTED || this == UNSUPPORTED_SERVICE
}
