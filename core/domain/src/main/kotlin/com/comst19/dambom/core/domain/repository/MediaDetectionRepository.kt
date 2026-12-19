package com.comst19.dambom.core.domain.repository

import com.comst19.dambom.core.domain.model.InlineHls
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.UnsupportedReason

interface MediaDetectionRepository {
    suspend fun detect(url: String): MediaDetectionResult

    suspend fun detectWebPage(url: String): MediaDetectionResult = detect(url)

    suspend fun detectInlineHls(
        playlist: InlineHls,
        headers: Map<String, String>,
    ): MediaDetectionResult = MediaDetectionResult.Unsupported(UnsupportedReason.UNSUPPORTED_FORMAT)

    suspend fun detectRequest(
        url: String,
        headers: Map<String, String>,
    ): MediaDetectionResult = detect(url)
}
