package com.comst19.dambom.feature.web

import com.comst19.dambom.core.common.net.hasStreamManifestExtension
import com.comst19.dambom.core.common.net.hasVideoFileExtension
import com.comst19.dambom.core.common.net.readableMediaTitle
import com.comst19.dambom.core.domain.model.MAX_MEDIA_CANDIDATES
import com.comst19.dambom.core.domain.model.MAX_MEDIA_URL_LENGTH
import com.comst19.dambom.core.domain.model.MediaCandidate
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.MediaResourceRequest

internal class WebMediaCandidates {
    private val attempted = linkedMapOf<String, Map<String, String>>()
    private val inlinePlaylists = mutableSetOf<String>()
    private val metadata = mutableMapOf<String, Metadata>()
    private val detected = linkedMapOf<String, MediaCandidate>()
    private val protectedKeys = mutableSetOf<String>()
    var hasProtectedMedia: Boolean = false
        private set
    val count: Int get() = detected.size
    val candidates: List<MediaCandidate> get() = detected.values.toList()

    fun claim(request: MediaResourceRequest): Boolean {
        if (request.inlineHls != null) {
            if (inlinePlaylists.size >= MAX_INLINE_PLAYLISTS || !inlinePlaylists.add(request.url)) return false
        }
        updateMetadata(request)
        val knownMedia = request.url.hasVideoFileExtension() || request.url.hasStreamManifestExtension()
        val budgetExhausted = attempted.size >= MAX_MEDIA_PROBES && request.url !in attempted
        val claimed = attempted[request.url] != request.headers && (knownMedia || !budgetExhausted)
        if (claimed) {
            if (budgetExhausted) attempted.remove(attempted.keys.first())
            attempted[request.url] = request.headers.toMap()
        }
        return claimed
    }

    private fun updateMetadata(request: MediaResourceRequest) {
        val key = request.url.detectedVideoKey()
        if (request.thumbnailUrl != null || request.title != null) {
            val previous = metadata[key]
            val updated =
                Metadata(
                    thumbnailUrl = request.thumbnailUrl ?: previous?.thumbnailUrl,
                    title = request.title ?: previous?.title,
                )
            if (key in metadata || metadata.size < MAX_MEDIA_CANDIDATES) metadata[key] = updated
            detected[key]?.let {
                detected[key] =
                    it.copy(
                        thumbnailUrl = updated.thumbnailUrl ?: it.thumbnailUrl,
                        title = updated.title ?: it.title,
                    )
            }
        }
    }

    fun rejectProtected(url: String) {
        hasProtectedMedia = true
        val key = url.detectedVideoKey()
        if (protectedKeys.size < MAX_MEDIA_CANDIDATES) protectedKeys.add(key)
        detected.remove(key)
    }

    fun merge(
        incoming: List<MediaCandidate>,
        preserveExistingTitle: Boolean = false,
        pageTitle: String = "",
        containsProtectedMedia: Boolean = false,
    ): Int {
        hasProtectedMedia = hasProtectedMedia || containsProtectedMedia
        incoming.take(MAX_MEDIA_CANDIDATES).forEach { candidate ->
            val key = candidate.url.detectedVideoKey()
            if (key in protectedKeys) return@forEach
            val previous = detected[key]
            val incomingTitle = candidate.title.readableMediaTitle() ?: pageTitle.readableMediaTitle().orEmpty()
            val existingTitle = previous?.title?.readableMediaTitle()?.takeIf { preserveExistingTitle }
            if (previous != null || detected.size < MAX_MEDIA_CANDIDATES) {
                detected[key] =
                    candidate.copy(
                        title = metadata[key]?.title?.readableMediaTitle() ?: existingTitle ?: incomingTitle,
                        requestHeaders = candidate.requestHeaders.ifEmpty { previous?.requestHeaders.orEmpty() },
                        variants = candidate.variants.ifEmpty { previous?.variants.orEmpty() },
                        thumbnailUrl = metadata[key]?.thumbnailUrl ?: candidate.thumbnailUrl ?: previous?.thumbnailUrl,
                        mimeType = candidate.mimeType ?: previous?.mimeType,
                    )
            }
        }
        return count
    }

    private data class Metadata(
        val thumbnailUrl: String?,
        val title: String?,
    )
}

internal fun shouldProbeMedia(url: String): Boolean =
    runCatching {
        if (url.length > MAX_MEDIA_URL_LENGTH) return@runCatching false
        val uri = java.net.URI(url)
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return@runCatching false
        val path = uri.path.orEmpty()
        url.hasVideoFileExtension() || url.hasStreamManifestExtension() ||
            path.substringAfterLast('/').substringAfterLast('.', "").lowercase() !in NON_MEDIA_EXTENSIONS
    }.getOrDefault(false)

internal const val MAX_MEDIA_PROBES = 128
private const val MAX_INLINE_PLAYLISTS = 4

private val NON_MEDIA_EXTENSIONS =
    setOf(
        "js",
        "css",
        "png",
        "jpg",
        "jpeg",
        "gif",
        "svg",
        "webp",
        "ico",
        "woff",
        "woff2",
        "ttf",
        "otf",
        "ts",
        "m4s",
        "aac",
        "mp3",
        "vtt",
        "srt",
        "map",
    )

internal fun directMediaResult(
    request: MediaResourceRequest,
    title: String,
): MediaDetectionResult.Success =
    MediaDetectionResult.Success(
        title,
        listOf(
            MediaCandidate(
                id = request.url.detectedVideoKey(),
                url = request.url,
                title =
                    request.title ?: title.ifBlank {
                        request.url
                            .substringBefore('?')
                            .substringAfterLast('/')
                            .substringBeforeLast('.')
                    },
                mimeType = null,
                contentLength = null,
                requestHeaders = request.headers,
                thumbnailUrl = request.thumbnailUrl,
            ),
        ),
    )
