package com.comst19.dambom.feature.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.comst19.dambom.core.common.ui.AppScreen
import com.comst19.dambom.core.common.ui.currentAdaptiveLayoutInfo
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.feature.library.component.FullscreenVideoPlayer
import com.comst19.dambom.feature.library.component.LibraryFileActions
import com.comst19.dambom.feature.library.component.MissingVideo
import com.comst19.dambom.feature.library.component.VideoActionsButton
import com.comst19.dambom.feature.library.component.VideoFavoriteButton
import com.comst19.dambom.feature.library.component.VideoPlayerPanel
import com.comst19.dambom.feature.library.component.rememberLibraryFileActions
import com.comst19.dambom.feature.library.file.rememberLocalVideoAvailable
import com.comst19.dambom.feature.library.pip.PipPlatformEffect
import com.comst19.dambom.feature.library.player.PlaybackQueuePosition
import com.comst19.dambom.feature.library.player.PlayerInteractionState
import com.comst19.dambom.feature.library.player.VideoPlayerHost
import com.comst19.dambom.feature.library.player.component.PlaybackOptions
import com.comst19.dambom.feature.library.player.component.PlaybackToggle
import com.comst19.dambom.feature.library.subtitle.playback.SubtitleCueSource
import com.comst19.dambom.feature.library.subtitle.playback.rememberSubtitleCues
import com.comst19.dambom.feature.library.vault.PrivateVideoWindowProtection
import java.io.File

@Composable
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
internal fun VideoPlayerRoute(
    id: String,
    isPrivate: Boolean = false,
    isVideoFullscreen: Boolean,
    onVideoFullscreenChange: (Boolean) -> Unit,
    onVideoRotate: () -> Unit,
    onPreserveFullscreenForVideo: (String) -> Unit = {},
    libraryViewModel: LibraryViewModel = hiltViewModel(),
    playerHost: VideoPlayerHost = hiltViewModel(),
    playerViewModel: VideoPlayerViewModel =
        hiltViewModel<VideoPlayerViewModel, VideoPlayerViewModel.Factory> { factory ->
            factory.create(playerHost.attachController())
        },
    rememberVideoAvailability: @Composable (DownloadTask?, Int) -> State<Boolean?> = ::rememberLocalVideoAvailable,
) {
    val detailState =
        remember(libraryViewModel, id) {
            libraryViewModel.observeVideo(id)
        }.collectAsStateWithLifecycle(initialValue = VideoDetailState.Loading).value
    val task = (detailState as? VideoDetailState.Ready)?.task
    val protectedVideo = shouldProtectVideoWindow(isPrivateHint = isPrivate, task = task)
    if (protectedVideo) {
        PrivateVideoWindowProtection()
    }
    var fileCheckRevision by remember { mutableIntStateOf(0) }
    val fileAvailability = rememberVideoAvailability(task, fileCheckRevision).value
    val isLocalVideoAvailable = fileAvailability == true
    val playableTask = task?.takeIf { isLocalVideoAvailable }
    val publicVideoAvailable =
        when {
            protectedVideo -> false
            detailState == VideoDetailState.Loading -> null
            task == null -> false
            else -> fileAvailability
        }
    val session =
        rememberVideoPlayerMediaSession(
            player = playerHost.player,
            publicVideoAvailable = publicVideoAvailable,
            onListeningDisconnected = playerViewModel::onListeningDisconnected,
        )

    fun refreshLocalVideoAvailability() {
        fileCheckRevision++
    }
    val multiplePanes = currentAdaptiveLayoutInfo().supportsMultiplePanes
    val fileActions =
        rememberLibraryFileActions(
            viewModel = libraryViewModel,
            onDelete = { video ->
                onVideoFullscreenChange(false)
                playerViewModel.stop(video.id)
                libraryViewModel.delete(video, closeDetail = true)
            },
        )

    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        refreshLocalVideoAvailability()
        playerViewModel.onUiStarted()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshLocalVideoAvailability()
        playerViewModel.onUiResumed()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { playerViewModel.onUiPaused() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        playerViewModel.onUiStopped(backgroundListening = session?.canPlayInBackground == true)
    }
    val resumePromptPosition by playerViewModel.resumePromptPosition.collectAsStateWithLifecycle()
    resumePromptPosition?.let { position ->
        AlertDialog(
            onDismissRequest = playerViewModel::dismissResumePrompt,
            title = { Text(stringResource(R.string.player_resume_title)) },
            text = { Text(stringResource(R.string.player_resume_message, position.toTimeText())) },
            confirmButton = {
                TextButton(onClick = { playerViewModel.answerResume(true) }) {
                    Text(stringResource(R.string.player_resume_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { playerViewModel.answerResume(false) }) {
                    Text(stringResource(R.string.player_resume_restart))
                }
            },
        )
    }
    LaunchedEffect(detailState, isVideoFullscreen, task, fileAvailability) {
        if (detailState == VideoDetailState.Loading || fileAvailability == null) return@LaunchedEffect
        if (playableTask != null) {
            playerViewModel.prepare(playableTask)
        } else {
            playerViewModel.stopUnavailableVideo()
        }
        refreshLocalVideoAvailability()
        if (shouldClearVideoFullscreen(isVideoFullscreen, playableTask != null)) {
            onVideoFullscreenChange(false)
        }
    }

    val scopeIsPrivate = task?.isPrivate ?: isPrivate
    val queuePosition by
        remember(libraryViewModel, id, scopeIsPrivate) {
            libraryViewModel.observeQueuePosition(id, scopeIsPrivate)
        }.collectAsStateWithLifecycle(initialValue = PlaybackQueuePosition())
    val continuousPlayback by playerViewModel.continuousPlayback.collectAsStateWithLifecycle()

    fun switchToVideo(
        targetId: String,
        autoPlay: Boolean,
    ) {
        if (isVideoFullscreen) onPreserveFullscreenForVideo(targetId)
        libraryViewModel.switchToQueuedVideo(
            targetId = targetId,
            isPrivate = scopeIsPrivate,
            autoPlay = autoPlay,
        )
    }

    val currentQueuePosition by rememberUpdatedState(queuePosition)
    val currentSwitchToVideo by rememberUpdatedState(::switchToVideo)
    LaunchedEffect(playerViewModel, id) {
        playerViewModel.advanceToNextEvent.collect { endedId ->
            val nextId = currentQueuePosition.nextId
            if (endedId == id && nextId != null) {
                currentSwitchToVideo(nextId, true)
            }
        }
    }

    PipPlatformEffect(
        player = playerHost.player,
        task = playableTask?.takeUnless { protectedVideo || session?.listening == true },
        isFullscreen = isVideoFullscreen,
        onPictureInPictureModeChanged = { inPictureInPictureMode ->
            if (inPictureInPictureMode) {
                playerViewModel.onPictureInPictureEntered()
            } else {
                playerViewModel.onPictureInPictureExited()
            }
        },
    ) { pipContentOnly, onVideoBoundsChanged ->
        VideoPlayerScreen(
            task = playableTask,
            player = playerHost.player,
            detailState = if (task != null && fileAvailability == null) VideoDetailState.Loading else detailState,
            fileActions = fileActions,
            onBack = libraryViewModel::goBack,
            showBack = task?.isPrivate == true || !multiplePanes,
            isVideoFullscreen = isVideoFullscreen,
            onVideoFullscreenChange = onVideoFullscreenChange,
            onVideoRotate = onVideoRotate,
            onPlayPauseRequest = playerViewModel::requestPlayPause,
            isPipContentOnly = pipContentOnly,
            onVideoBoundsChanged = onVideoBoundsChanged,
            options =
                PlaybackOptions(
                    continuous = PlaybackToggle(continuousPlayback, playerViewModel::setContinuousPlayback),
                    background =
                        session?.takeIf { it.hasAudio }?.let {
                            PlaybackToggle(it.listening, it::changeListening)
                        },
                ),
            onPrevious =
                if (queuePosition.hasQueue) {
                    {
                        queuePosition.previousId?.let { targetId ->
                            switchToVideo(targetId, autoPlay = playerHost.player.playWhenReady)
                        }
                    }
                } else {
                    null
                },
            onNext =
                if (queuePosition.hasQueue) {
                    {
                        queuePosition.nextId?.let { targetId ->
                            switchToVideo(targetId, autoPlay = playerHost.player.playWhenReady)
                        }
                    }
                } else {
                    null
                },
            hasPrevious = queuePosition.previousId != null,
            hasNext = queuePosition.nextId != null,
            queueIndex = queuePosition.currentIndex,
            queueCount = queuePosition.totalCount,
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
internal fun VideoPlayerScreen(
    task: DownloadTask?,
    player: Player,
    fileActions: LibraryFileActions,
    onBack: () -> Unit,
    showBack: Boolean,
    isVideoFullscreen: Boolean,
    onVideoFullscreenChange: (Boolean) -> Unit,
    onVideoRotate: () -> Unit,
    isPipContentOnly: Boolean = false,
    onVideoBoundsChanged: (androidx.compose.ui.unit.IntRect?) -> Unit = {},
    detailState: VideoDetailState = VideoDetailState.NotFound,
    onPlayPauseRequest: (() -> Unit)? = null,
    options: PlaybackOptions = PlaybackOptions(),
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    hasPrevious: Boolean = false,
    hasNext: Boolean = false,
    queueIndex: Int = -1,
    queueCount: Int = 0,
) {
    val interaction = rememberSaveable(task?.id, saver = PlayerInteractionState.Saver) { PlayerInteractionState() }
    val subtitleUri = remember(task?.localFilePath) { task?.localFilePath?.let { Uri.fromFile(File(it)) } }
    val subtitleCues by rememberSubtitleCues(subtitleUri)
    val subtitleSource = SubtitleCueSource(subtitleUri, subtitleCues)
    SideEffect { interaction.hasSubtitles = subtitleCues.isNotEmpty() }
    LaunchedEffect(isVideoFullscreen) {
        if (!isVideoFullscreen) interaction.locked = false
    }
    BackHandler(enabled = isVideoFullscreen || interaction.locked) {
        if (!interaction.locked) onVideoFullscreenChange(false)
    }
    val showRotationControl = shouldShowFullscreenRotationControl(LocalConfiguration.current.smallestScreenWidthDp)

    if ((isVideoFullscreen || isPipContentOnly) && task != null) {
        FullscreenVideoPlayer(
            task = task,
            player = player,
            interaction = interaction,
            subtitleSource = subtitleSource,
            fileActions = fileActions,
            onDismiss = { onVideoFullscreenChange(false) },
            onRotate = onVideoRotate,
            showRotationControl = showRotationControl,
            isPipContentOnly = isPipContentOnly,
            onVideoBoundsChanged = onVideoBoundsChanged,
            onPlayPauseRequest = onPlayPauseRequest,
            options = options,
            onPrevious = onPrevious,
            onNext = onNext,
            hasPrevious = hasPrevious,
            hasNext = hasNext,
        )
    } else {
        AppScreen(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = task?.title ?: stringResource(R.string.player_title),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon =
                        if (showBack) {
                            {
                                IconButton(onClick = onBack) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                        contentDescription = stringResource(R.string.player_back),
                                    )
                                }
                            }
                        } else {
                            {}
                        },
                    actions = {
                        task?.let {
                            VideoFavoriteButton(task = it, onToggle = fileActions.onToggleFavorite)
                            TextButton(onClick = { onVideoFullscreenChange(true) }) {
                                Text(stringResource(R.string.player_fullscreen))
                            }
                            VideoActionsButton(
                                task = it,
                                actions = fileActions,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                        }
                    },
                )
            },
        ) { innerPadding ->
            if (task == null) {
                val modifier = Modifier.fillMaxSize().padding(innerPadding).consumeWindowInsets(innerPadding)
                if (detailState == VideoDetailState.Loading || detailState == VideoDetailState.Error) {
                    Box(modifier, contentAlignment = Alignment.Center) {
                        Text(
                            stringResource(
                                if (detailState == VideoDetailState.Loading) {
                                    R.string.player_loading
                                } else {
                                    R.string.player_load_error
                                },
                            ),
                            modifier = Modifier.padding(horizontal = 24.dp),
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    MissingVideo(modifier)
                }
            } else {
                VideoPlayerPanel(
                    task = task,
                    player = player,
                    interaction = interaction,
                    subtitleSource = subtitleSource,
                    onPlayPauseRequest = onPlayPauseRequest,
                    onOpenOriginal = { fileActions.onOpenOriginal(task) },
                    onCopyLink = { fileActions.onCopyLink(task) },
                    onShareLink = { fileActions.onShareLink(task) },
                    options = options,
                    onPrevious = onPrevious,
                    onNext = onNext,
                    hasPrevious = hasPrevious,
                    hasNext = hasNext,
                    queueIndex = queueIndex,
                    queueCount = queueCount,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding),
                )
            }
        }
    }
}

internal fun shouldProtectVideoWindow(
    isPrivateHint: Boolean,
    task: DownloadTask?,
): Boolean = task?.isPrivate == true || (task == null && isPrivateHint)

internal fun shouldClearVideoFullscreen(
    isVideoFullscreen: Boolean,
    hasVideo: Boolean,
): Boolean = isVideoFullscreen && !hasVideo

internal fun shouldShowFullscreenRotationControl(smallestScreenWidthDp: Int): Boolean =
    smallestScreenWidthDp < ROTATION_MIN_SMALLEST_WIDTH_DP

internal fun Long.toTimeText(): String {
    val totalSeconds = coerceAtLeast(0L) / 1_000L
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) {
        "%d:%02d:%02d".format(hours, minutes, seconds)
    } else {
        "%d:%02d".format(minutes, seconds)
    }
}

private const val ROTATION_MIN_SMALLEST_WIDTH_DP = 600
