package com.comst19.dambom.feature.library.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

internal data class PlaybackQueue(
    val videoIds: List<String> = emptyList(),
    val isPrivate: Boolean = false,
)

internal data class PlaybackQueuePosition(
    val previousId: String? = null,
    val nextId: String? = null,
    val currentIndex: Int = -1,
    val totalCount: Int = 0,
) {
    val hasQueue: Boolean
        get() = totalCount > 1 && currentIndex >= 0
}

@Singleton
internal class PlaybackQueueHolder
    @Inject
    constructor() {
        private val mutableQueue = MutableStateFlow(PlaybackQueue())
        val queue: StateFlow<PlaybackQueue> = mutableQueue.asStateFlow()
        private val pendingAutoPlayId = AtomicReference<String?>(null)

        fun setQueue(
            videoIds: List<String>,
            isPrivate: Boolean,
        ) {
            pendingAutoPlayId.set(null)
            mutableQueue.value = PlaybackQueue(videoIds = videoIds.distinct(), isPrivate = isPrivate)
        }

        fun clearPrivateQueue() {
            if (mutableQueue.value.isPrivate) {
                mutableQueue.value = PlaybackQueue()
                pendingAutoPlayId.set(null)
            }
        }

        fun requestAutoPlay(videoId: String) {
            pendingAutoPlayId.set(videoId)
        }

        fun consumeAutoPlay(videoId: String): Boolean {
            val pending = pendingAutoPlayId.get()
            return pending == videoId && pendingAutoPlayId.compareAndSet(pending, null)
        }
    }

internal fun resolveQueuePosition(
    queue: PlaybackQueue,
    currentId: String,
    currentIsPrivate: Boolean,
    availableIds: Set<String>,
): PlaybackQueuePosition {
    if (queue.isPrivate != currentIsPrivate) return PlaybackQueuePosition()
    val validIds = queue.videoIds.filter { it in availableIds }
    val index = validIds.indexOf(currentId)
    return when {
        index < 0 -> {
            PlaybackQueuePosition()
        }

        validIds.size <= 1 -> {
            PlaybackQueuePosition(currentIndex = 0, totalCount = 1)
        }

        else -> {
            PlaybackQueuePosition(
                previousId = validIds.getOrNull(index - 1),
                nextId = validIds.getOrNull(index + 1),
                currentIndex = index,
                totalCount = validIds.size,
            )
        }
    }
}
