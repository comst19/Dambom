package com.comst19.dambom.feature.library.pip

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ComponentActivityPipPlatformTest {
    @Before
    fun supportPip() {
        shadowOf(RuntimeEnvironment.getApplication().packageManager)
            .setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
    }

    @Test
    fun `leaving video detail disables PiP while the host is alive`() {
        val activity = Robolectric.buildActivity(PipActivity::class.java).create().get()
        val controller = enablePip(activity)

        controller.dispose()

        assertEquals(listOf(true, false), activity.autoEnter)
    }

    @Test
    fun `disposing a finishing host does not send PiP params`() {
        val activity = Robolectric.buildActivity(PipActivity::class.java).create().get()
        val controller = enablePip(activity)

        activity.finish()
        assertTrue(activity.isFinishing)
        controller.dispose()

        assertEquals(listOf(true), activity.autoEnter)
    }

    @Test
    fun `disposing a destroyed host does not send PiP params`() {
        val host = Robolectric.buildActivity(PipActivity::class.java).create()
        val activity = host.get()
        val controller = enablePip(activity)

        host.destroy()
        assertTrue(activity.isDestroyed)
        assertFalse(activity.isFinishing)
        controller.dispose()

        assertEquals(listOf(true), activity.autoEnter)
    }

    private fun enablePip(activity: PipActivity): PipPlatformController {
        val controller = PipPlatformController(ComponentActivityPipPlatform(activity))
        controller.update(PipPlatformState(PipEligibility(true, true, true, true)))
        return controller
    }

    private class PipActivity : ComponentActivity() {
        val autoEnter = mutableListOf<Boolean>()

        override fun setPictureInPictureParams(params: PictureInPictureParams) {
            autoEnter += params.isAutoEnterEnabled
        }
    }
}
