package com.comst19.dambom.feature.detection.share

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.comst19.dambom.core.designsystem.DambomTheme
import com.comst19.dambom.core.domain.model.MediaCandidate
import com.comst19.dambom.core.domain.model.MediaVariant
import com.comst19.dambom.core.domain.model.NetworkAccessState
import com.comst19.dambom.core.domain.model.NetworkConnection
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.feature.detection.contract.DetectionUiState
import com.comst19.dambom.feature.detection.contract.ShareSaveUiState
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en")
class ShareSaveContentTest {
    @get:Rule val composeRule = createComposeRule()

    private val events = mutableListOf<String>()

    @Test
    fun `single video chooses quality in the sheet and saves`() {
        show(ShareSaveUiState.Choose(content()))
        composeRule.onNodeWithText("Save video").assertExists()
        composeRule.onNodeWithText("360p").performClick()
        composeRule.onNodeWithText("Download 1").performClick()
        assertEquals(listOf("variant:1:low", "save"), events)
    }

    @Test
    fun `submitting disables saving`() {
        show(ShareSaveUiState.Submitting(content()))
        composeRule.onNodeWithText("Adding 1").assertIsNotEnabled()
    }

    @Test
    fun `wifi only on a metered network blocks saving with a reason`() {
        show(
            ShareSaveUiState.Choose(content()),
            NetworkAccessState(NetworkConnection.METERED, wifiOnlyDownloads = true),
        )
        composeRule.onNodeWithText("Download 1").assertIsNotEnabled()
        composeRule.onNodeWithText("Wi-Fi only is on. Waiting for a Wi-Fi connection.").assertExists()
    }

    @Test
    fun `blocked link shows the reason with only a close action`() {
        show(ShareSaveUiState.Failed(UnsupportedReason.DRM_PROTECTED))
        composeRule.onNodeWithText("This video is protected.").assertExists()
        composeRule.onNodeWithText("Find in browser").assertDoesNotExist()
        composeRule.onNodeWithText("Close").performClick()
        assertEquals(listOf("close"), events)
    }

    @Test
    fun `missing media offers the browser`() {
        show(ShareSaveUiState.Failed(UnsupportedReason.NO_MEDIA))
        composeRule.onNodeWithText("Find in browser").assertIsEnabled().performClick()
        assertEquals(listOf("browser"), events)
    }

    @Test
    fun `offline loading explains the wait`() {
        show(ShareSaveUiState.Loading, NetworkAccessState(NetworkConnection.OFFLINE))
        composeRule.onNodeWithText("Internet connection required").assertExists()
    }

    private fun show(
        state: ShareSaveUiState,
        access: NetworkAccessState = NetworkAccessState(NetworkConnection.UNMETERED),
    ) {
        composeRule.setContent {
            DambomTheme {
                ShareSaveContent(
                    uiState = state,
                    networkAccess = access,
                    onToggleCandidate = { events += "toggle:$it" },
                    onSelectVariant = { id, variant -> events += "variant:$id:$variant" },
                    onSave = { events += "save" },
                    onOpenBrowser = { events += "browser" },
                    onClose = { events += "close" },
                )
            }
        }
    }

    private fun content() =
        DetectionUiState.Content(
            pageTitle = "Page",
            candidates =
                persistentListOf(
                    MediaCandidate(
                        id = "1",
                        url = "high",
                        title = "Clip",
                        mimeType = "video/mp4",
                        contentLength = null,
                        variants =
                            listOf(
                                MediaVariant("high", "video/mp4", null, "1080p"),
                                MediaVariant("low", "video/mp4", null, "360p"),
                            ),
                    ),
                ),
            selectedIds = persistentSetOf("1"),
            automaticQuality = true,
        )
}
