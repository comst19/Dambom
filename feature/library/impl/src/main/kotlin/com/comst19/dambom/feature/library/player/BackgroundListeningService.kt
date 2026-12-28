package com.comst19.dambom.feature.library.player

import android.content.Intent
import android.os.Binder
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@OptIn(UnstableApi::class)
internal class BackgroundListeningService : MediaSessionService() {
    override fun onCreate() {
        super.onCreate()
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).setNotificationId(PLAYBACK_NOTIFICATION_ID).build(),
        )
    }

    internal inner class LocalBinder : Binder() {
        val service: BackgroundListeningService
            get() = this@BackgroundListeningService
    }

    override fun onBind(intent: Intent?): IBinder? {
        val binder = super.onBind(intent)
        return if (intent?.action == ACTION_LISTEN) LocalBinder() else binder
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = sessions.singleOrNull()

    fun detach(session: MediaSession) {
        if (isSessionAdded(session)) removeSession(session)
        if (sessions.isEmpty()) stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        pauseAllPlayersAndStopSelf()
    }

    companion object {
        const val ACTION_LISTEN = "com.comst19.dambom.LISTEN"

        // Media3's default 1001 is already used for download progress.
        private const val PLAYBACK_NOTIFICATION_ID = 1002
    }
}
