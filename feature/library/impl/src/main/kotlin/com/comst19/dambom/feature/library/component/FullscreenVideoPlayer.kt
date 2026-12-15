package com.comst19.dambom.feature.library.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.state.rememberPlayPauseButtonState
import androidx.media3.ui.compose.state.rememberProgressStateWithTickInterval
import com.comst19.dambom.core.common.ui.player.DambomPlayerControls
import com.comst19.dambom.core.common.ui.player.KeepScreenOnWhilePlaying
import com.comst19.dambom.core.designsystem.DambomIconTooltip
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.feature.library.R
import com.comst19.dambom.feature.library.player.PlayerInteractionState
import com.comst19.dambom.feature.library.player.component.PlayerLockButton
import com.comst19.dambom.feature.library.player.component.PlayerSettingsButton
import com.comst19.dambom.feature.library.subtitle.playback.SubtitleCueSource
import com.comst19.dambom.feature.library.subtitle.playback.SubtitleToggleButton
import com.comst19.dambom.feature.library.subtitle.playback.TranslatedSubtitleOverlay
import kotlin.math.roundToInt

@Composable
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Suppress("LongParameterList", "LongMethod")
internal fun FullscreenVideoPlayer(
    task: DownloadTask,
    player: Player,
    interaction: PlayerInteractionState,
    subtitleSource: SubtitleCueSource,
    fileActions: LibraryFileActions,
    onDismiss: () -> Unit,
    onRotate: () -> Unit,
    showRotationControl: Boolean,
    isPipContentOnly: Boolean,
    onVideoBoundsChanged: (IntRect?) -> Unit,
    onPlayPauseRequest: (() -> Unit)? = null,
    continuousPlayback: Boolean = true,
    onContinuousPlaybackChange: ((Boolean) -> Unit)? = null,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    hasPrevious: Boolean = false,
    hasNext: Boolean = false,
) {
    val playPauseState = rememberPlayPauseButtonState(player)
    KeepScreenOnWhilePlaying(player, enabled = !isPipContentOnly)
    val surfaceDescription = stringResource(R.string.player_surface_description, task.title)
    val toggleControlsLabel = stringResource(R.string.player_toggle_controls)
    var selectedContentMode by rememberSaveable(task.id) { mutableStateOf(FullscreenContentMode.Fit) }
    val controls = rememberPlayerControlsState(task.id, isPlaying = !playPauseState.showPlay)
    val contentMode = fullscreenContentModeFor(selectedContentMode, isPipContentOnly)
    val currentOnVideoBoundsChanged by rememberUpdatedState(onVideoBoundsChanged)
    LaunchedEffect(isPipContentOnly) { if (isPipContentOnly) selectedContentMode = FullscreenContentMode.Fit }
    FullscreenSystemBars(enabled = !isPipContentOnly)
    DisposableEffect(task.id) {
        onDispose { currentOnVideoBoundsChanged(null) }
    }
    Surface(modifier = Modifier.fillMaxSize(), color = Color.Black, contentColor = Color.White) {
        if (isPipContentOnly) {
            FullscreenContentFrame(player, surfaceDescription, Modifier.fillMaxSize(), onVideoBoundsChanged, contentMode)
        } else {
            Box(Modifier.fillMaxSize().clipToBounds()) {
                FullscreenContentFrame(
                    player,
                    surfaceDescription,
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = interaction.scale
                        scaleY = interaction.scale
                        translationX = interaction.panX
                        translationY = interaction.panY
                    },
                    onVideoBoundsChanged,
                    contentMode,
                )
                TranslatedSubtitleOverlay(
                    player,
                    subtitleSource,
                    interaction.subtitlesEnabled,
                    bottomPadding = if (controls.isVisible && !interaction.locked) 80.dp else 28.dp,
                    fontSize = 18.sp,
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .fullscreenPlayerGestures(
                            interaction = interaction,
                            toggleControlsLabel = toggleControlsLabel,
                            onToggleControls = controls::toggle,
                            onContentModeChanged = { selectedContentMode = it },
                        ),
                )
                if (interaction.locked) {
                    Column(
                        Modifier.align(Alignment.TopEnd).windowInsetsPadding(WindowInsets.displayCutout).padding(16.dp),
                        horizontalAlignment = Alignment.End,
                    ) {
                        Text(
                            stringResource(R.string.player_locked_status),
                            Modifier.background(Color.Black.copy(alpha = 0.72f)).padding(8.dp),
                        )
                        PlayerLockButton(interaction)
                    }
                }
                AnimatedVisibility(
                    visible = controls.isVisible && !interaction.locked,
                    enter = fadeIn(tween(FULLSCREEN_CONTROLS_FADE_MILLIS)),
                    exit = fadeOut(tween(FULLSCREEN_CONTROLS_FADE_MILLIS)),
                    modifier = Modifier.matchParentSize(),
                ) {
                    Box(Modifier.fillMaxSize().clipToBounds()) {
                        FullscreenOverlayControls(
                            task,
                            player,
                            interaction,
                            fileActions,
                            onDismiss,
                            onRotate,
                            showRotationControl,
                            contentMode,
                            {
                                selectedContentMode = contentMode.toggled()
                                interaction.resetZoom()
                            },
                            playPauseState.showPlay,
                            playPauseState.isEnabled,
                            onPlayPauseRequest ?: playPauseState::onClick,
                            controls::onInteraction,
                            controls::onInteractionChanged,
                            continuousPlayback,
                            onContinuousPlaybackChange,
                            onPrevious,
                            onNext,
                            hasPrevious,
                            hasNext,
                        )
                    }
                }
            }
        }
    }
}

@Composable
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@Suppress("LongParameterList", "LongMethod")
private fun BoxScope.FullscreenOverlayControls(
    task: DownloadTask,
    player: Player,
    interaction: PlayerInteractionState,
    fileActions: LibraryFileActions,
    onDismiss: () -> Unit,
    onRotate: () -> Unit,
    showRotationControl: Boolean,
    contentMode: FullscreenContentMode,
    onContentModeToggle: () -> Unit,
    showPlay: Boolean,
    playEnabled: Boolean,
    onPlayPause: () -> Unit,
    onInteraction: () -> Unit,
    onInteractionChanged: (Boolean) -> Unit,
    continuousPlayback: Boolean = true,
    onContinuousPlaybackChange: ((Boolean) -> Unit)? = null,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    hasPrevious: Boolean = false,
    hasNext: Boolean = false,
) {
    val progressState = rememberProgressStateWithTickInterval(player, PROGRESS_TICK_MILLIS)
    Surface(
        modifier =
            Modifier.align(Alignment.TopStart).fillMaxWidth().windowInsetsPadding(
                WindowInsets.displayCutout.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
        color = Color.Black.copy(alpha = FULLSCREEN_CONTROLS_SCRIM_ALPHA),
        contentColor = Color.White,
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            DambomIconTooltip(stringResource(R.string.player_exit_fullscreen)) {
                IconButton(onDismiss) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.player_exit_fullscreen)) }
            }
            Text(
                text = task.title,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            SubtitleToggleButton(interaction)
            PlayerSettingsButton(
                player = player,
                interaction = interaction,
                contentMode = contentMode,
                onContentModeToggle = onContentModeToggle,
                onRotate = if (showRotationControl) onRotate else null,
                onExpandedChange = onInteractionChanged,
                continuousPlayback = continuousPlayback,
                onContinuousPlaybackChange = onContinuousPlaybackChange,
            )
            VideoActionsButton(task = task, actions = fileActions, showFavoriteAction = true)
        }
    }
    DambomPlayerControls(
        player = player,
        showPlay = showPlay,
        playEnabled = playEnabled,
        onPlayPause = onPlayPause,
        positionMillis = { progressState.currentPositionMs },
        durationMillis = { progressState.durationMs },
        contentColor = Color.White,
        onInteraction = onInteraction,
        onInteractionChanged = onInteractionChanged,
        modifier = Modifier.fillMaxSize(),
        timelineModifier =
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.displayCutout.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal).union(
                        WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                    ),
                ).background(Color.Black.copy(alpha = FULLSCREEN_CONTROLS_SCRIM_ALPHA))
                .padding(horizontal = 24.dp, vertical = 12.dp),
        onPrevious = onPrevious,
        onNext = onNext,
        hasPrevious = hasPrevious,
        hasNext = hasNext,
    )
}

@Composable
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
private fun FullscreenContentFrame(
    player: Player,
    surfaceDescription: String,
    modifier: Modifier,
    onVideoBoundsChanged: (IntRect?) -> Unit,
    contentMode: FullscreenContentMode,
) = ContentFrame(
    player = player,
    shutter = {},
    surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
    contentScale = contentMode.contentScale,
    modifier =
        modifier
            .background(Color.Black)
            .onGloballyPositioned { coordinates ->
                onVideoBoundsChanged(coordinates.boundsInWindow().toIntRect())
            }.semantics {
                contentDescription = surfaceDescription
            },
)

private fun androidx.compose.ui.geometry.Rect.toIntRect() =
    IntRect(left.roundToInt(), top.roundToInt(), right.roundToInt(), bottom.roundToInt())

@Composable
private fun FullscreenSystemBars(enabled: Boolean) {
    val view = LocalView.current
    val window = (view.context as? android.app.Activity)?.window
    DisposableEffect(enabled, view, window) {
        if (!enabled) return@DisposableEffect onDispose {}
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { controller?.show(WindowInsetsCompat.Type.systemBars()) }
    }
}

private const val FULLSCREEN_CONTROLS_FADE_MILLIS = 180
private const val FULLSCREEN_CONTROLS_SCRIM_ALPHA = 0.72f
