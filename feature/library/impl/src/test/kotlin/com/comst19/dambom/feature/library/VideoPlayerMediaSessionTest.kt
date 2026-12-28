package com.comst19.dambom.feature.library

import android.app.Application
import android.content.ComponentName
import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.comst19.dambom.feature.library.player.BackgroundListeningService
import com.comst19.dambom.feature.library.player.Media3VideoPlaybackController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoPlayerMediaSessionTest {
    @get:Rule val composeRule = createComposeRule()

    @Test
    fun `an enabled session survives reloading but is released when the public file is unavailable`() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val service = Robolectric.buildService(BackgroundListeningService::class.java).create()
        shadowOf(application).setComponentNameAndServiceForBindService(
            ComponentName(application, BackgroundListeningService::class.java),
            service.get().LocalBinder(),
        )
        val player = ExoPlayer.Builder(application).build()
        val available = mutableStateOf<Boolean?>(true)
        var current: VideoPlayerMediaSession? = null
        var disconnections = 0
        try {
            composeRule.setContent {
                current = rememberVideoPlayerMediaSession(player, available.value) { disconnections++ }
            }
            val session = composeRule.runOnIdle { checkNotNull(current) }
            composeRule.runOnIdle {
                session.onTracksChanged(selectedAudio())
                session.changeListening(true)
                assertTrue(session.listening)
                available.value = null
            }
            composeRule.runOnIdle {
                assertSame(session, current)
                assertTrue(session.listening)
                available.value = false
            }
            composeRule.runOnIdle {
                assertNull(current)
                assertFalse(session.listening)
                assertEquals(1, disconnections)
            }
        } finally {
            composeRule.runOnIdle { available.value = false }
            composeRule.waitForIdle()
            player.release()
            service.destroy()
        }
    }

    @Test
    fun `listening requires a selected audio track`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val player = ExoPlayer.Builder(context).build()
        val session = VideoPlayerMediaSession(context, player) {}
        session.attach()
        try {
            session.changeListening(true)
            assertFalse(session.listening)
            assertFalse(session.canPlayInBackground)
            session.onTracksChanged(selectedAudio())
            assertTrue(session.hasAudio)
            session.onPlaybackStateChanged(Player.STATE_IDLE)
            assertFalse(session.hasAudio)
            session.onTracksChanged(selectedAudio())
            session.onTracksChanged(Tracks.EMPTY)
            assertFalse(session.hasAudio)
        } finally {
            session.release()
            player.release()
        }
    }

    private fun selectedAudio(): Tracks {
        val group = TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())
        val selected = Tracks.Group(group, false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
        return Tracks(listOf(selected))
    }

    @Test
    fun `audio only mode disables just the video track and restores selection on return`() {
        val controller = Media3VideoPlaybackController(ApplicationProvider.getApplicationContext<Context>())
        val player = controller.player
        try {
            val original = player.trackSelectionParameters
            controller.audioOnly = true
            assertEquals(setOf(C.TRACK_TYPE_VIDEO), player.trackSelectionParameters.disabledTrackTypes)
            controller.audioOnly = false
            assertEquals(original, player.trackSelectionParameters)
        } finally {
            controller.release()
        }
    }

    @Test
    fun `overlapping outgoing and incoming details can own sessions together`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val outgoing = ExoPlayer.Builder(context).build()
        val incoming = ExoPlayer.Builder(context).build()
        val visible = mutableStateOf(true)
        try {
            composeRule.setContent {
                if (visible.value) {
                    rememberVideoPlayerMediaSession(outgoing, publicVideoAvailable = true) {}
                    rememberVideoPlayerMediaSession(incoming, publicVideoAvailable = true) {}
                    Text("both sessions attached")
                }
            }
            composeRule.onNodeWithText("both sessions attached").assertIsDisplayed()
        } finally {
            composeRule.runOnIdle { visible.value = false }
            composeRule.waitForIdle()
            outgoing.release()
            incoming.release()
        }
    }
}
