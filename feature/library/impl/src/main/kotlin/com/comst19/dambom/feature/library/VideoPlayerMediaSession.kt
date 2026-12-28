package com.comst19.dambom.feature.library

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.comst19.dambom.feature.library.player.BackgroundListeningService
import java.util.UUID

@Composable
internal fun rememberVideoPlayerMediaSession(
    player: Player,
    publicVideoAvailable: Boolean?,
    onListeningDisconnected: () -> Unit,
): VideoPlayerMediaSession? {
    val context = LocalContext.current.applicationContext
    val session = remember(context, player) { VideoPlayerMediaSession(context, player, onListeningDisconnected) }
    // A lifecycle restart briefly reloads the same file. Keep an active listener until the result is known.
    if (publicVideoAvailable == false || (publicVideoAvailable == null && !session.listening)) return null
    DisposableEffect(session) {
        session.attach()
        onDispose { session.release() }
    }
    return session
}

@OptIn(UnstableApi::class)
internal class VideoPlayerMediaSession(
    private val context: Context,
    private val player: Player,
    private val onListeningDisconnected: () -> Unit,
) : Player.Listener {
    private lateinit var session: MediaSession
    private var connection by mutableStateOf<ListeningConnection?>(null)
    var hasAudio by mutableStateOf(false)
        private set
    val listening: Boolean
        get() = connection != null

    val canPlayInBackground: Boolean
        get() = connection?.service?.isPlaybackOngoing == true

    fun attach() {
        val builder = MediaSession.Builder(context, player).setId(UUID.randomUUID().toString())
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
            builder.setSessionActivity(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        }
        session = builder.build()
        player.addListener(this)
        onTracksChanged(player.currentTracks)
    }

    override fun onTracksChanged(tracks: Tracks) {
        hasAudio = player.playerError == null && tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
        if (!hasAudio) changeListening(false)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_IDLE) hasAudio = false
        if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) changeListening(false)
    }

    fun changeListening(enabled: Boolean) {
        if (enabled == listening || (enabled && !hasAudio)) return
        if (enabled) {
            val intent =
                Intent(context, BackgroundListeningService::class.java)
                    .setAction(BackgroundListeningService.ACTION_LISTEN)
            val binding = ListeningConnection()
            if (context.bindService(intent, binding, Context.BIND_AUTO_CREATE)) {
                connection = binding
            } else {
                context.unbindService(binding)
            }
        } else {
            val binding = connection ?: return
            connection = null
            binding.service?.detach(session)
            context.unbindService(binding)
            onListeningDisconnected()
        }
    }

    fun release() {
        changeListening(false)
        player.removeListener(this)
        session.release()
    }

    private inner class ListeningConnection : ServiceConnection {
        var service: BackgroundListeningService? = null
            private set

        override fun onServiceConnected(
            name: ComponentName,
            binder: IBinder,
        ) {
            if (connection !== this) return
            val connected = (binder as BackgroundListeningService.LocalBinder).service
            service = connected
            connected.addSession(session)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            if (connection === this) changeListening(false)
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)

        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
    }
}
