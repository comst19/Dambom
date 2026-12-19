package com.comst19.dambom.feature.downloads

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.comst19.dambom.core.designsystem.DambomTheme
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.feature.downloads.component.DownloadQueueActions
import com.comst19.dambom.feature.downloads.component.DownloadTaskActions
import com.comst19.dambom.feature.downloads.component.DownloadsActions
import com.comst19.dambom.feature.downloads.component.DownloadsContent
import com.comst19.dambom.feature.downloads.component.DownloadsNavigationActions
import com.comst19.dambom.feature.downloads.contract.DownloadsSnapshot
import com.comst19.dambom.feature.downloads.contract.DownloadsUiState
import com.comst19.dambom.feature.downloads.contract.DownloadsViewMode
import kotlinx.collections.immutable.toPersistentList
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class DownloadsViewportTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun gridReachesPendingCleanupAfterScrolling() = verifyCleanup(DownloadsViewMode.GRID)

    @Test
    fun listReachesPendingCleanupAfterScrolling() = verifyCleanup(DownloadsViewMode.LIST)

    private fun verifyCleanup(mode: DownloadsViewMode) {
        val tasks = List(12) { task("queued-$it") } + task("pending").copy(deletePending = true)
        val state = DownloadsUiState(DownloadsSnapshot(tasks.toPersistentList()), mode)
        val cancelled = mutableListOf<String>()
        val actions =
            DownloadsActions(
                navigation = DownloadsNavigationActions({}, {}, {}),
                task = DownloadTaskActions({}, {}, cancelled::add, {}),
                queue = DownloadQueueActions({}, {}),
            )
        val label = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.downloads_delete_retry)
        compose.setContent {
            DambomTheme {
                Box(Modifier.size(320.dp, 400.dp)) {
                    DownloadsContent(state, canDownload = false, actions)
                }
            }
        }

        compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
        compose.onNodeWithText(label).assertIsDisplayed().performClick()
        assertEquals(listOf("pending"), cancelled)
    }

    private fun task(id: String) =
        DownloadTask(
            id = id,
            url = "https://example.com/$id.mp4",
            sourcePageUrl = "https://example.com",
            title = id,
            mimeType = "video/mp4",
            expectedBytes = 100L,
            downloadedBytes = 0L,
            quality = "720p",
            status = DownloadStatus.QUEUED,
            failureReason = null,
            localFileName = null,
            createdAtMillis = 1L,
            updatedAtMillis = 1L,
        )
}
