package com.comst19.dambom.feature.downloads

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.comst19.dambom.core.designsystem.DambomTheme
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.feature.downloads.component.DownloadTaskActions
import com.comst19.dambom.feature.downloads.component.DownloadTaskCard
import com.comst19.dambom.feature.downloads.contract.DownloadsViewMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en")
class DownloadProgressTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun `unknown length uses indeterminate progress instead of zero percent`() {
        showTask(expectedBytes = null, status = DownloadStatus.DOWNLOADING)
        assertProgress(ProgressBarRangeInfo.Indeterminate)
    }

    @Test
    fun `paused download keeps the received fraction visible`() {
        showTask(expectedBytes = 100L, status = DownloadStatus.PAUSED)
        assertProgress(ProgressBarRangeInfo(0.25f, 0f..1f))
    }

    @Test
    fun `pending deletion exposes only cleanup retry`() {
        val task = downloadTestTask("pending", DownloadStatus.DOWNLOADING, 25L, 100L).copy(deletePending = true)
        val calls = mutableListOf<String>()
        composeRule.setContent {
            DambomTheme {
                DownloadTaskCard(
                    task = task,
                    viewMode = DownloadsViewMode.GRID,
                    canDownload = true,
                    actions =
                        DownloadTaskActions(
                            onPause = { calls += "pause" },
                            onResume = { calls += "resume" },
                            onCancel = { calls += "delete $it" },
                            onRetry = { calls += "retry" },
                        ),
                )
            }
        }

        composeRule.onNodeWithText("Deletion cleanup needed").assertIsDisplayed()
        composeRule.onNodeWithText("Pause").assertDoesNotExist()
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
        composeRule.onNodeWithText("Retry deletion").performClick()

        assertEquals(listOf("delete pending"), calls)
    }

    private fun assertProgress(info: ProgressBarRangeInfo) {
        composeRule
            .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, info))
            .assertCountEquals(1)
    }

    private fun showTask(
        expectedBytes: Long?,
        status: DownloadStatus,
    ) {
        val task = downloadTestTask("progress", status, 25L, expectedBytes)
        composeRule.setContent {
            DambomTheme {
                DownloadTaskCard(task, DownloadsViewMode.GRID, true, DownloadTaskActions({}, {}, {}, {}))
            }
        }
    }
}
