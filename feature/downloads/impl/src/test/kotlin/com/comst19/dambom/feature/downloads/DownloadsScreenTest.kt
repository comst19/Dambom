package com.comst19.dambom.feature.downloads

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.comst19.dambom.core.designsystem.DambomTheme
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.feature.downloads.component.DownloadQueueActions
import com.comst19.dambom.feature.downloads.component.DownloadTaskActions
import com.comst19.dambom.feature.downloads.component.DownloadsActions
import com.comst19.dambom.feature.downloads.component.DownloadsNavigationActions
import com.comst19.dambom.feature.downloads.contract.DownloadsSnapshot
import com.comst19.dambom.feature.downloads.contract.DownloadsUiState
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w411dp-h891dp")
class DownloadsScreenTest {
    @get:Rule val compose = createComposeRule()

    private val current = mutableStateOf(DownloadsUiState())
    private val calls = mutableListOf<String>()
    private val actions =
        DownloadsActions(
            navigation = DownloadsNavigationActions({}, {}) { current.value = current.value.copy(viewMode = it) },
            task =
                DownloadTaskActions(
                    onPause = { calls += "pause $it" },
                    onResume = { calls += "resume $it" },
                    onCancel = { calls += "cancel $it" },
                    onRetry = { calls += "retry $it" },
                ),
            queue = DownloadQueueActions({ calls += "pause all" }, { calls += "resume all" }),
        )

    @Test
    fun `progress updates preserve the top bar and task actions`() {
        showDownload("first", DownloadStatus.DOWNLOADING)
        compose.setContent { DambomTheme { DownloadsScreen(current.value, canDownload = true, actions) } }
        repeat(10) { tick ->
            compose.runOnIdle { showDownload("first", DownloadStatus.DOWNLOADING, tick + 1L) }
            compose.onNodeWithContentDescription("View as list").assertIsDisplayed()
        }
        compose.onNodeWithText("Pause").performClick()
        compose.onNodeWithText("Pause all").performClick()
        compose.onNodeWithContentDescription("View as list").performClick()
        compose.onNodeWithContentDescription("View as grid").assertIsDisplayed()
        compose.runOnIdle { showDownload("second", DownloadStatus.PAUSED) }
        compose.onNodeWithText("Resume").performClick()
        compose.onNodeWithText("Resume all").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("pause first", "pause all", "resume second", "resume all", "cancel second"), calls)
    }

    @Test
    fun `offline blocks retry and pending removal targets the correct id in either mode`() {
        showDownload("failed", DownloadStatus.FAILED)
        compose.setContent { DambomTheme { DownloadsScreen(current.value, canDownload = false, actions) } }
        compose.onNodeWithText("Retry").assertIsNotEnabled()
        compose.onNodeWithText("Remove from list").performClick()
        compose.runOnIdle { showDownload("pending", DownloadStatus.PAUSED, pending = true) }
        compose.onNodeWithText("Retry deletion").performClick()
        compose.onNodeWithContentDescription("View as list").performClick()
        compose.onNodeWithText("Retry deletion").performClick()
        assertEquals(listOf("cancel failed", "cancel pending", "cancel pending"), calls)
    }

    private fun showDownload(
        id: String,
        status: DownloadStatus,
        received: Long = 0L,
        pending: Boolean = false,
    ) {
        val task = downloadTestTask(id, status, received, 100L).copy(deletePending = pending)
        current.value = current.value.copy(queue = DownloadsSnapshot(persistentListOf(task)))
    }
}
