package com.comst19.dambom.feature.web

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.comst19.dambom.core.designsystem.DambomTheme
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.feature.web.component.WebRescanButton
import com.comst19.dambom.feature.web.component.WebToolbar
import com.comst19.dambom.feature.web.contract.WebDetectionState
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "ko")
class WebDetectionFeedbackTest {
    @get:Rule val composeRule = createComposeRule()

    private val generation = mutableStateOf<Long?>(null)
    private val detection = mutableStateOf<WebDetectionState>(WebDetectionState.Idle)

    @Before
    fun showPage() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            DambomTheme {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().weight(1f).padding(16.dp), contentAlignment = Alignment.BottomStart) {
                        WebRescanButton(detection.value, generation.value) {}
                    }
                    WebToolbar(null, true, detection.value, {})
                }
            }
        }
    }

    private fun updatePage(change: () -> Unit) {
        composeRule.runOnIdle(change)
        composeRule.mainClock.advanceTimeBy(32)
        composeRule.waitForIdle()
    }

    @Test
    fun missingKeyExplainsWhyDownloadIsDisabledAndOtherVideosRemainAvailable() {
        composeRule.mainClock.autoAdvance = true
        composeRule.runOnIdle { detection.value = WebDetectionState.NotFound(UnsupportedReason.HLS_KEY_UNAVAILABLE) }
        composeRule.onNodeWithText("서버에서 영상 키를 받을 수 없어 저장할 수 없어요.").assertIsDisplayed()
        composeRule.onNodeWithText("다운로드할 수 없어요").assertIsNotEnabled()
        composeRule.onNodeWithText("감지된 영상 없음").assertDoesNotExist()
        composeRule.runOnIdle { detection.value = WebDetectionState.Found(1, hasUnavailableKey = true) }
        composeRule.onNodeWithText("보호된 영상은 목록에서 제외했어요.").assertIsDisplayed()
        composeRule.onNodeWithText("영상 1개 열기").assertIsEnabled()
    }

    @Test
    fun quickDetectionNeverShowsFailureOrPlaybackHint() {
        composeRule.mainClock.advanceTimeBy(3_000)
        composeRule.onNodeWithText("영상 감지 중").assertIsDisplayed()
        composeRule.onNodeWithText(HINT).assertDoesNotExist()
        updatePage { generation.value = 1L }
        composeRule.mainClock.advanceTimeBy(1_800)
        composeRule.onNodeWithText(HINT).assertDoesNotExist()
        updatePage { detection.value = WebDetectionState.Found(1) }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.onNodeWithText(HINT).assertDoesNotExist()
        composeRule.onNodeWithText(EMPTY).assertDoesNotExist()
        composeRule.onNodeWithText("영상 1개 열기").assertIsEnabled()
    }

    @Test
    fun newPageRestartsDelayAndDetectionDismissesVisibleHint() {
        updatePage { generation.value = 1L }
        composeRule.mainClock.advanceTimeBy(1_800)
        updatePage { generation.value = 2L }
        composeRule.mainClock.advanceTimeBy(600)
        composeRule.onNodeWithText(HINT).assertDoesNotExist()
        composeRule.mainClock.advanceTimeBy(1_700)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText(HINT).assertIsDisplayed()
        updatePage { detection.value = WebDetectionState.Found(2) }
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.onNodeWithText(HINT).assertDoesNotExist()
        composeRule.onNodeWithText("영상 2개 열기").assertIsEnabled()
    }

    @Test
    fun playbackHintDoesNotRepeatOnTheSamePage() {
        updatePage { generation.value = 1L }
        composeRule.mainClock.advanceTimeBy(2_200)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText(HINT).assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(4_000)
        updatePage { generation.value = 1L }
        composeRule.mainClock.advanceTimeBy(2_400)
        composeRule.onNodeWithText(HINT).assertDoesNotExist()
    }

    @Test
    fun manualMissShowsOnlyTheManualMessage() {
        updatePage { generation.value = 1L }
        composeRule.mainClock.advanceTimeBy(500)
        updatePage { detection.value = WebDetectionState.NotFound(UnsupportedReason.NO_MEDIA) }
        composeRule.mainClock.advanceTimeBy(350)
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(200)
        composeRule.onNodeWithText(EMPTY).assertIsDisplayed()
        composeRule.onNodeWithText(HINT).assertDoesNotExist()
        updatePage { detection.value = WebDetectionState.Found(1) }
        composeRule.mainClock.advanceTimeBy(64)
        composeRule.onNodeWithText(EMPTY).assertDoesNotExist()
    }
}

private const val HINT = "영상을 재생하면 자동으로 감지할 수 있어요."
private const val EMPTY = "저장할 수 있는 영상을 찾지 못했어요."
