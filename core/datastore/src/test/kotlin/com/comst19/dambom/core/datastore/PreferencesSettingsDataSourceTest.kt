package com.comst19.dambom.core.datastore

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import app.cash.turbine.test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class PreferencesSettingsDataSourceTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun `default and updates are emitted by DataStore`() =
        runTest {
            val scope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
            val store =
                PreferenceDataStoreFactory.create(scope = scope) {
                    temporaryFolder.root.resolve("settings.preferences_pb")
                }
            val source = PreferencesSettingsDataSource(store)

            source.settings.test {
                assertEquals(StoredSettings(), awaitItem())
                source.setThemeMode("DARK")
                assertEquals(StoredSettings(themeMode = "DARK"), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            source.settings.test {
                assertEquals(StoredSettings(themeMode = "DARK"), awaitItem())
                source.setClipboardSuggestion(promptShown = true, enabled = true)
                assertEquals(
                    StoredSettings(
                        themeMode = "DARK",
                        clipboardPromptShown = true,
                        clipboardSuggestionEnabled = true,
                    ),
                    awaitItem(),
                )
                cancelAndIgnoreRemainingEvents()
            }
            source.settings.test {
                awaitItem()
                source.setWifiOnlyDownloads(true)
                assertEquals(
                    StoredSettings(
                        themeMode = "DARK",
                        clipboardPromptShown = true,
                        clipboardSuggestionEnabled = true,
                        wifiOnlyDownloads = true,
                    ),
                    awaitItem(),
                )
                cancelAndIgnoreRemainingEvents()
            }
            source.settings.test {
                awaitItem()
                source.setDownloadLocation(enabled = false, treeUri = "content://downloads/tree/dambom")
                assertEquals(
                    StoredSettings(
                        themeMode = "DARK",
                        clipboardPromptShown = true,
                        clipboardSuggestionEnabled = true,
                        wifiOnlyDownloads = true,
                        useConfiguredDownloadLocation = false,
                        downloadTreeUri = "content://downloads/tree/dambom",
                    ),
                    awaitItem(),
                )
                cancelAndIgnoreRemainingEvents()
            }
            scope.cancel()
        }

    @Test
    fun `shared download policy survives reopening the DataStore`() =
        runTest {
            val path = temporaryFolder.root.resolve("shared.preferences_pb")
            val firstScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
            val source = PreferencesSettingsDataSource(PreferenceDataStoreFactory.create(scope = firstScope) { path })
            source.setPlaybackSpeed(1.5f)
            source.setSharedLinkAutoDownload(true)
            source.setSharedLinkQuality("PREFERRED_RESOLUTION", 720)
            source.setAutoExportCompletedDownloads(true)
            source.setContinuousPlayback(false)
            source.setLibrarySort("NAME")
            firstScope.cancel()
            testScheduler.advanceUntilIdle()
            val reopenedScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
            val reopened =
                PreferencesSettingsDataSource(PreferenceDataStoreFactory.create(scope = reopenedScope) { path })
            reopened.settings.test {
                val settings = awaitItem()
                assertEquals(1.5f, settings.playbackSpeed)
                assertEquals(true, settings.sharedLinkAutoDownload)
                assertEquals("PREFERRED_RESOLUTION", settings.sharedLinkQuality)
                assertEquals(720, settings.sharedLinkResolution)
                assertEquals(true, settings.autoExportCompletedDownloads)
                assertEquals(false, settings.continuousPlayback)
                assertEquals("NAME", settings.librarySort)
                cancelAndIgnoreRemainingEvents()
            }
            reopenedScope.cancel()
        }

    @Test
    fun `transient read failure recovers updates without a new subscription`() =
        runTest {
            val store = TransientIoDataStore()
            val source = PreferencesSettingsDataSource(store)
            source.settings.test {
                assertEquals(StoredSettings(), awaitItem())
                source.setThemeMode("DARK")
                advanceTimeBy(1_000)
                runCurrent()
                assertEquals(StoredSettings(themeMode = "DARK"), awaitItem())
                source.setWifiOnlyDownloads(true)
                assertEquals(StoredSettings(themeMode = "DARK", wifiOnlyDownloads = true), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test fun `read failure after successful settings does not temporarily reset user preferences`() =
        runTest {
            val values =
                androidx.datastore.preferences.core.mutablePreferencesOf(
                    androidx.datastore.preferences.core
                        .booleanPreferencesKey("wifi_only_downloads") to true,
                    androidx.datastore.preferences.core
                        .stringPreferencesKey("theme_mode") to "DARK",
                )
            val failRead = kotlinx.coroutines.CompletableDeferred<Unit>()
            val recovered = kotlinx.coroutines.CompletableDeferred<Unit>()
            var reads = 0
            val store =
                object : androidx.datastore.core.DataStore<Preferences> {
                    override val data =
                        flow {
                            reads++
                            if (reads == 1) {
                                emit(values)
                                failRead.await()
                                throw IOException("Read failed after a valid snapshot")
                            }
                            emit(values)
                            recovered.await()
                        }

                    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                        error("Not used")
                    }
                }
            val source = PreferencesSettingsDataSource(store)
            source.settings.test {
                val expected = StoredSettings(themeMode = "DARK", wifiOnlyDownloads = true)
                assertEquals(expected, awaitItem())
                failRead.complete(Unit)
                runCurrent()
                expectNoEvents()
                advanceTimeBy(1_000)
                runCurrent()
                assertEquals(expected, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `read IOException emits the system theme default`() =
        runTest {
            val source = PreferencesSettingsDataSource(IoExceptionDataStore)

            source.settings.test {
                assertEquals(StoredSettings(), awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }
}

private object IoExceptionDataStore : androidx.datastore.core.DataStore<Preferences> {
    override val data = flow<Preferences> { throw IOException("Read failed") }

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = error("Not used")
}

private class TransientIoDataStore : androidx.datastore.core.DataStore<Preferences> {
    private var firstRead = true
    private val values =
        MutableStateFlow(
            androidx.datastore.preferences.core
                .emptyPreferences(),
        )
    override val data =
        flow {
            if (firstRead) {
                firstRead = false
                throw IOException("Temporary read failure")
            }
            emitAll(values)
        }

    override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
        transform(values.value).also { values.value = it }
}
