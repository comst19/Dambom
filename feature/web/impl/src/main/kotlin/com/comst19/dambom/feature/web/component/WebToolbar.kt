package com.comst19.dambom.feature.web.component

import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.ScreenSearchDesktop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.comst19.dambom.core.designsystem.DambomTheme
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.feature.web.R
import com.comst19.dambom.feature.web.contract.WebDetectionState
import com.comst19.dambom.feature.web.contract.WebHistoryState
import com.comst19.dambom.feature.web.webview.WebNavigationFailure
import kotlinx.coroutines.delay
import com.comst19.dambom.core.common.ui.R as CommonR

@Composable
internal fun WebToolbar(
    webView: WebView?,
    canRefresh: Boolean,
    detectionState: WebDetectionState,
    onOpenDetectedMedia: () -> Unit,
    historyState: WebHistoryState = WebHistoryState(),
) {
    Column {
        WebDownloadNotice(detectionState)
        WebToolbarActions(webView, historyState, canRefresh, detectionState, onOpenDetectedMedia)
    }
}

@Composable
private fun WebToolbarActions(
    webView: WebView?,
    historyState: WebHistoryState,
    canRefresh: Boolean,
    detectionState: WebDetectionState,
    onOpenDetectedMedia: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = { webView?.goBack() },
            enabled = webView != null && historyState.canGoBack,
        ) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.web_go_back))
        }
        IconButton(
            onClick = { webView?.goForward() },
            enabled = webView != null && historyState.canGoForward,
        ) {
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, stringResource(R.string.web_go_forward))
        }
        IconButton(onClick = { webView?.reload() }, enabled = canRefresh) {
            Icon(Icons.Outlined.Refresh, stringResource(R.string.web_refresh))
        }
        Spacer(Modifier.weight(1f))
        TextButton(
            onClick = onOpenDetectedMedia,
            enabled = detectionState is WebDetectionState.Found,
        ) {
            Text(detectionState.resultLabel())
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun WebRescanButton(
    detectionState: WebDetectionState,
    finishedGeneration: Long?,
    onScan: () -> Unit,
) {
    val message = detectionState.rescanMessage(finishedGeneration)
    if (message == null) {
        RescanAction(onScan)
        return
    }
    key(finishedGeneration, detectionState) {
        val tooltipState = rememberTooltipState()
        LaunchedEffect(tooltipState) {
            if (detectionState == WebDetectionState.Idle) delay(PLAYBACK_HINT_DELAY_MILLIS)
            tooltipState.show()
        }
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
            tooltip = { PlainTooltip { Text(stringResource(message)) } },
            state = tooltipState,
        ) {
            RescanAction(onScan)
        }
    }
}

@Composable
private fun RescanAction(onScan: () -> Unit) {
    FloatingActionButton(onClick = onScan) {
        Icon(
            imageVector = Icons.Outlined.ScreenSearchDesktop,
            contentDescription = stringResource(R.string.web_rescan),
        )
    }
}

@Composable
internal fun WebNavigationErrorContent(
    failure: WebNavigationFailure,
    onRetry: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Outlined.Language,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
            Text(stringResource(failure.titleRes), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(failure.descriptionRes),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            if (failure.retryable) {
                Spacer(Modifier.height(20.dp))
                Button(onClick = onRetry) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null)
                    Text(text = stringResource(R.string.web_retry), modifier = Modifier.padding(start = 8.dp))
                }
            }
            if (failure.canOpenExternal) {
                TextButton(onClick = onOpenExternal) { Text(stringResource(R.string.web_open_external)) }
                Text(
                    text = stringResource(R.string.web_external_download_notice),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

internal fun WebDetectionState.rescanMessage(finishedGeneration: Long?): Int? =
    when {
        finishedGeneration == null -> null
        this == WebDetectionState.Idle -> R.string.web_playback_hint
        this is WebDetectionState.NotFound && reason in EMPTY_SCAN_REASONS -> R.string.web_rescan_empty
        else -> null
    }

@Composable
private fun WebDetectionState.resultLabel(): String =
    when (this) {
        WebDetectionState.Idle, WebDetectionState.Scanning -> {
            stringResource(R.string.web_detecting)
        }

        is WebDetectionState.Found -> {
            stringResource(R.string.web_open_detected_count, count)
        }

        is WebDetectionState.NotFound -> {
            if (reason == UnsupportedReason.HLS_KEY_UNAVAILABLE) {
                stringResource(CommonR.string.web_download_unavailable)
            } else {
                stringResource(R.string.web_no_detected_video)
            }
        }
    }

private const val PLAYBACK_HINT_DELAY_MILLIS = 2_000L
private val EMPTY_SCAN_REASONS = setOf(UnsupportedReason.NO_MEDIA, UnsupportedReason.UNSUPPORTED_FORMAT)

@Preview(locale = "ko", widthDp = 360, showBackground = true)
@Composable
private fun UnavailableDownloadPreview() {
    DambomTheme {
        WebToolbar(null, true, WebDetectionState.NotFound(UnsupportedReason.HLS_KEY_UNAVAILABLE), {})
    }
}

@Preview(locale = "ko", widthDp = 360, showBackground = true)
@Composable
private fun MixedDownloadsPreview() {
    DambomTheme {
        WebToolbar(null, true, WebDetectionState.Found(1, hasUnavailableKey = true), {})
    }
}
