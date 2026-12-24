package com.comst19.dambom.core.data.repository

import app.cash.turbine.test
import com.comst19.dambom.core.datastore.SettingsDataSource
import com.comst19.dambom.core.datastore.StoredSettings
import com.comst19.dambom.core.domain.model.LibrarySort
import com.comst19.dambom.core.domain.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DefaultSettingsRepositoryTest {
    @Test
    fun `supported playback speeds persist and unsupported speeds are rejected`() =
        runTest {
            val repository = DefaultSettingsRepository(FakeSettingsDataSource())
            repository.settings.test {
                assertEquals(1f, awaitItem().playbackSpeed)
                repository.setPlaybackSpeed(1.75f)
                assertEquals(1.75f, awaitItem().playbackSpeed)
                org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                    kotlinx.coroutines.runBlocking { repository.setPlaybackSpeed(1.1f) }
                }
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `settings map DataStore values to domain and persist updates`() =
        runTest {
            val dataSource = FakeSettingsDataSource()
            val repository = DefaultSettingsRepository(dataSource)

            repository.settings.test {
                assertEquals(ThemeMode.SYSTEM, awaitItem().themeMode)

                repository.setThemeMode(ThemeMode.DARK)

                assertEquals(ThemeMode.DARK, awaitItem().themeMode)

                repository.setClipboardSuggestion(promptShown = true, enabled = true)

                val clipboardSettings = awaitItem()
                assertEquals(true, clipboardSettings.clipboardPromptShown)
                assertEquals(true, clipboardSettings.clipboardSuggestionEnabled)

                repository.setWifiOnlyDownloads(true)

                assertEquals(true, awaitItem().wifiOnlyDownloads)

                repository.setDownloadLocation(enabled = false, treeUri = "content://downloads/tree/dambom")

                val downloadLocation = awaitItem()
                assertEquals(false, downloadLocation.useConfiguredDownloadLocation)
                assertEquals("content://downloads/tree/dambom", downloadLocation.downloadTreeUri)
                assertEquals(false, downloadLocation.autoExportCompletedDownloads)
                assertEquals(true, downloadLocation.continuousPlayback)

                repository.setAutoExportCompletedDownloads(true)
                assertEquals(true, awaitItem().autoExportCompletedDownloads)

                repository.setContinuousPlayback(false)
                assertEquals(false, awaitItem().continuousPlayback)

                repository.setLibrarySort(LibrarySort.LARGEST)
                assertEquals(LibrarySort.LARGEST, awaitItem().librarySort)

                dataSource.setLibrarySort("UNKNOWN")
                assertEquals(LibrarySort.RECENT, awaitItem().librarySort)
                cancelAndIgnoreRemainingEvents()
            }
        }
}

private class FakeSettingsDataSource : SettingsDataSource {
    private val settingsState = MutableStateFlow(StoredSettings())

    override val settings: Flow<StoredSettings> = settingsState

    override suspend fun setPlaybackSpeed(speed: Float) {
        settingsState.value = settingsState.value.copy(playbackSpeed = speed)
    }

    override suspend fun setThemeMode(value: String) {
        settingsState.value = settingsState.value.copy(themeMode = value)
    }

    override suspend fun setClipboardSuggestion(
        promptShown: Boolean,
        enabled: Boolean,
    ) {
        settingsState.value =
            settingsState.value.copy(
                clipboardPromptShown = promptShown,
                clipboardSuggestionEnabled = enabled,
            )
    }

    override suspend fun setSharedLinkAutoDownload(enabled: Boolean) = Unit

    override suspend fun setSharedLinkQuality(
        quality: String,
        resolution: Int,
    ) = Unit

    override suspend fun setWifiOnlyDownloads(enabled: Boolean) {
        settingsState.value = settingsState.value.copy(wifiOnlyDownloads = enabled)
    }

    override suspend fun setDownloadLocation(
        enabled: Boolean,
        treeUri: String?,
    ) {
        settingsState.value =
            settingsState.value.copy(
                useConfiguredDownloadLocation = enabled,
                downloadTreeUri = treeUri,
            )
    }

    override suspend fun setAutoExportCompletedDownloads(enabled: Boolean) {
        settingsState.value = settingsState.value.copy(autoExportCompletedDownloads = enabled)
    }

    override suspend fun setContinuousPlayback(enabled: Boolean) {
        settingsState.value = settingsState.value.copy(continuousPlayback = enabled)
    }

    override suspend fun setLibrarySort(value: String) {
        settingsState.value = settingsState.value.copy(librarySort = value)
    }
}
