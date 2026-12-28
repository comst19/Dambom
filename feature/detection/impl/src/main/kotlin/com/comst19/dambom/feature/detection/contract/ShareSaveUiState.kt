package com.comst19.dambom.feature.detection.contract

import androidx.compose.runtime.Immutable
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.domain.model.UnsupportedReason

@Immutable
internal sealed interface ShareSaveUiState {
    data object Loading : ShareSaveUiState

    @Immutable
    data class Choose(
        val content: DetectionUiState.Content,
    ) : ShareSaveUiState

    @Immutable
    data class Submitting(
        val content: DetectionUiState.Content,
    ) : ShareSaveUiState

    @Immutable
    data class Saved(
        val content: DetectionUiState.Content,
        val message: UiText,
    ) : ShareSaveUiState

    /** [reason]이 null이면 감지 도중 예외가 발생한 상태입니다. */
    @Immutable
    data class Failed(
        val reason: UnsupportedReason?,
    ) : ShareSaveUiState {
        val canOpenBrowser: Boolean
            get() = reason == null || (reason != UnsupportedReason.INVALID_URL && !reason.blocksDownload)
    }
}
