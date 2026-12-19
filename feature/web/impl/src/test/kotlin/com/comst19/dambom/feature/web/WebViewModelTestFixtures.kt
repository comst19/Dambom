package com.comst19.dambom.feature.web

import androidx.lifecycle.SavedStateHandle
import com.comst19.dambom.core.domain.model.MediaDetectionResult
import com.comst19.dambom.core.domain.model.UnsupportedReason
import com.comst19.dambom.core.domain.repository.MediaDetectionRepository
import com.comst19.dambom.core.navigation.NavigationDispatcher
import com.comst19.dambom.core.navigation.NavigationEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

internal fun createWebViewModel(savedStateHandle: SavedStateHandle = SavedStateHandle()) =
    WebViewModel(FakeMediaDetectionRepository, FakeNavigationDispatcher, savedStateHandle)

internal class ControllableMediaDetectionRepository : MediaDetectionRepository {
    private val result = CompletableDeferred<MediaDetectionResult>()

    override suspend fun detect(url: String): MediaDetectionResult = result.await()

    fun complete(value: MediaDetectionResult) {
        result.complete(value)
    }
}

internal object FakeMediaDetectionRepository : MediaDetectionRepository {
    override suspend fun detect(url: String) = MediaDetectionResult.Unsupported(UnsupportedReason.NO_MEDIA)
}

internal object FakeNavigationDispatcher : NavigationDispatcher {
    override val events: Flow<NavigationEvent> = emptyFlow()

    override suspend fun dispatch(event: NavigationEvent) = Unit
}

internal const val FIRST_PAGE_URL = "https://example.com/first"
internal const val SECOND_PAGE_URL = "https://example.com/second"
