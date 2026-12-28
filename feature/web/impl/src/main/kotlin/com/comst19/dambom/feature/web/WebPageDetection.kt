package com.comst19.dambom.feature.web

import com.comst19.dambom.core.common.net.hasStreamManifestExtension
import com.comst19.dambom.core.common.net.hasVideoFileExtension
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.MediaResourceRequest
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.feature.web.contract.WebDetectionState
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal class WebPageDetection(
    val generation: Long?,
    val blocked: Boolean = false,
) {
    val media = WebMediaCandidates()
    var postMedia = XPostMedia()
    var scan: Job? = null
    private var missingHlsKey = false
    private var automaticallyScanned = false
    private val probes = mutableSetOf<Job>()

    fun shouldScanAutomatically(): Boolean {
        if (automaticallyScanned) return false
        automaticallyScanned = true
        return scan?.isActive != true
    }

    fun applyScan(
        url: String,
        result: MediaDetectionResult,
        automatic: Boolean,
    ): WebDetectionState? {
        when (result) {
            is MediaDetectionResult.Success -> {
                media.merge(result.candidates, containsProtectedMedia = result.hasProtectedMedia)
            }

            is MediaDetectionResult.Unsupported -> {
                if (result.reason == UnsupportedReason.DRM_PROTECTED) media.rejectProtected(url)
                if (media.count == 0 && !media.hasProtectedMedia && !missingHlsKey) {
                    return if (automatic) null else WebDetectionState.NotFound(result.reason)
                }
            }
        }
        return detectionState()
    }

    suspend fun probe(
        request: MediaResourceRequest,
        title: String,
        repository: MediaDetectionRepository,
        slots: Semaphore,
    ): MediaDetectionResult? {
        val direct = request.url.hasVideoFileExtension()
        val limit = if (request.url.hasStreamManifestExtension()) MAX_MEDIA_PROBES else MAX_PENDING_UNKNOWN
        val full = !direct && request.inlineHls == null && probes.size >= limit
        if (full || !media.claim(request)) return null
        return if (direct) {
            directMediaResult(request, title)
        } else {
            probeStream(request, repository, slots)
        }
    }

    private suspend fun probeStream(
        request: MediaResourceRequest,
        repository: MediaDetectionRepository,
        slots: Semaphore,
    ): MediaDetectionResult {
        val job = currentCoroutineContext().job
        probes.add(job)
        return try {
            slots.withPermit {
                request.inlineHls?.let { repository.detectInlineHls(it, request.headers) }
                    ?: repository.detectRequest(request.url, request.headers)
            }
        } finally {
            probes.remove(job)
        }
    }

    fun applyProbe(
        sourceUrl: String,
        title: String,
        result: MediaDetectionResult,
    ): WebDetectionState? {
        when (result) {
            is MediaDetectionResult.Unsupported -> {
                when (result.reason) {
                    UnsupportedReason.DRM_PROTECTED -> media.rejectProtected(sourceUrl)
                    UnsupportedReason.HLS_KEY_UNAVAILABLE -> missingHlsKey = true
                    else -> return null
                }
            }

            is MediaDetectionResult.Success -> {
                media.merge(
                    result.candidates,
                    preserveExistingTitle = true,
                    pageTitle = title,
                    containsProtectedMedia = result.hasProtectedMedia,
                )
            }
        }
        return detectionState()
    }

    fun detectionState(): WebDetectionState =
        when {
            media.count > 0 -> WebDetectionState.Found(media.count, media.hasProtectedMedia, missingHlsKey)
            media.hasProtectedMedia -> WebDetectionState.NotFound(UnsupportedReason.DRM_PROTECTED)
            missingHlsKey -> WebDetectionState.NotFound(UnsupportedReason.HLS_KEY_UNAVAILABLE)
            else -> WebDetectionState.Idle
        }

    fun cancel() {
        scan?.cancel()
        probes.toList().forEach(Job::cancel)
    }
}

private const val RESERVED_MANIFEST_SLOTS = 4
private const val MAX_PENDING_UNKNOWN = MAX_MEDIA_PROBES - RESERVED_MANIFEST_SLOTS
