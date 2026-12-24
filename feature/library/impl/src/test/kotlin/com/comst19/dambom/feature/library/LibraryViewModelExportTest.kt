package com.comst19.dambom.feature.library

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.comst19.dambom.core.common.ui.AppEvent
import com.comst19.dambom.core.common.ui.AppEventBus
import com.comst19.dambom.core.common.ui.UiText
import com.comst19.dambom.core.domain.model.AppSettings
import com.comst19.dambom.core.domain.model.LibrarySort
import com.comst19.dambom.core.domain.model.PrivateVideoSession
import com.comst19.dambom.core.domain.model.SharedLinkQuality
import com.comst19.dambom.core.domain.model.ThemeMode
import com.comst19.dambom.core.domain.repository.SettingsRepository
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.core.testing.SpyNavigationDispatcher
import com.comst19.dambom.feature.library.export.ExportDocumentStore
import com.comst19.dambom.feature.library.file.LibraryFileManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryViewModelExportTest {
    @get:Rule val dispatcherRule = MainDispatcherRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val createdFiles = mutableListOf<File>()

    @After
    fun tearDown() {
        createdFiles.forEach(File::delete)
        createdFiles.clear()
        context.noBackupFilesDir.resolve("pending-exports").deleteRecursively()
    }

    @Test
    fun `exportRestored discards destination document and notifies failure when source task is missing`() =
        runTest(dispatcherRule.dispatcher) {
            val provider =
                FakeLibraryDocumentsProvider().apply {
                    attachInfo(
                        context,
                        ProviderInfo().apply {
                            authority = DOCUMENTS_AUTHORITY
                            exported = true
                        },
                    )
                }
            ShadowContentResolver.registerProviderInternal(DOCUMENTS_AUTHORITY, provider)
            val destination = DocumentsContract.buildDocumentUri(DOCUMENTS_AUTHORITY, "missing.mp4")
            val events = AppEventBus()
            val viewModel = createViewModel(tasks = emptyList(), events = events)

            viewModel.exportRestored("missing-id", destination.toString())
            runCurrent()

            assertEquals(listOf(destination), provider.deletedUris)
            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.library_export_failure)),
                events.events.first(),
            )
        }

    @Test
    fun `exportToConfiguredLocation clears expired folder permission and reports validity`() =
        runTest(dispatcherRule.dispatcher) {
            val source = createSourceFile(byteArrayOf(1, 2, 3))
            val task = libraryTestVideo(source.path)
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FDambom"
            val settings =
                RecordingSettingsRepository(
                    AppSettings(
                        useConfiguredDownloadLocation = true,
                        downloadTreeUri = treeUri,
                    ),
                )
            val events = AppEventBus()
            val viewModel = createViewModel(tasks = listOf(task), settings = settings, events = events)

            assertFalse(viewModel.hasValidConfiguredDownloadLocation(treeUri))
            assertTrue(viewModel.hasValidConfiguredDownloadLocation(null))

            viewModel.exportToConfiguredLocation(task)
            runCurrent()

            assertFalse(settings.settings.value.useConfiguredDownloadLocation)
            assertNull(settings.settings.value.downloadTreeUri)
            assertEquals(listOf(false to null), settings.downloadLocationUpdates)
            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.library_export_location_permission_expired)),
                events.events.first(),
            )
        }

    @Test
    fun `exportToConfiguredLocation saves to default downloads when no tree uri is configured`() =
        runTest(dispatcherRule.dispatcher) {
            val payload = byteArrayOf(11, 22, 33, 44)
            val source = createSourceFile(payload)
            val task = libraryTestVideo(source.path)
            val insertedDestination = Uri.parse("content://media/external/downloads/42")
            val output = ByteArrayOutputStream()
            val mediaProvider = registerFakeMediaStore(insertedDestination, output)
            val settings =
                RecordingSettingsRepository(
                    AppSettings(
                        useConfiguredDownloadLocation = true,
                        downloadTreeUri = null,
                    ),
                )
            val events = AppEventBus()
            val viewModel = createViewModel(tasks = listOf(task), settings = settings, events = events)

            viewModel.exportToConfiguredLocation(task)
            runCurrent()

            assertEquals(MediaStore.Downloads.EXTERNAL_CONTENT_URI, mediaProvider.lastInsertedCollection)
            assertEquals(insertedDestination, mediaProvider.lastUpdatedUri)
            assertEquals(0, mediaProvider.lastUpdatedValues?.getAsInteger(MediaStore.Video.Media.IS_PENDING))
            assertEquals(0, mediaProvider.deleteCalls)
            assertArrayEquals(payload, output.toByteArray())
            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.library_export_success)),
                events.events.first(),
            )
        }

    @Test
    fun `exportSelectedToConfiguredLocation exports public videos, skips private, and reports partial failures`() =
        runTest(dispatcherRule.dispatcher) {
            val payloadA = byteArrayOf(1, 2, 3)
            val sourceA = createSourceFile(payloadA)
            val taskA = libraryTestVideo(sourceA.path).copy(id = "video-a", title = "Video A")
            val missingTaskB = libraryTestVideo("/non-existent/missing.mp4").copy(id = "video-b", title = "Video B")
            val privateSource = createSourceFile(byteArrayOf(9, 9))
            val privateTaskC =
                libraryTestVideo(privateSource.path).copy(
                    id = "video-c",
                    title = "Private C",
                    isPrivate = true,
                )

            val insertedDestination = Uri.parse("content://media/external/downloads/99")
            val output = ByteArrayOutputStream()
            registerFakeMediaStore(insertedDestination, output)

            val events = AppEventBus()
            val session = PrivateVideoSession().apply { unlock() }
            val viewModel =
                createViewModel(
                    tasks = listOf(taskA, missingTaskB, privateTaskC),
                    settings =
                        RecordingSettingsRepository(
                            AppSettings(useConfiguredDownloadLocation = true, downloadTreeUri = null),
                        ),
                    events = events,
                    session = session,
                )

            viewModel.selectAllVisible(listOf(taskA.id, missingTaskB.id, privateTaskC.id))
            val collector = backgroundScope.launch { viewModel.uiState.take(3).toList(mutableListOf()) }
            runCurrent()

            viewModel.exportSelectedToConfiguredLocation(setOf(taskA.id, missingTaskB.id, privateTaskC.id))
            runCurrent()

            assertArrayEquals(payloadA, output.toByteArray())
            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.library_export_selected_partial, listOf(1, 1))),
                events.events.first(),
            )
            assertFalse(viewModel.isExportingSelection.value)
            assertFalse(taskA.id in viewModel.uiState.value.selectedIds)
            assertTrue(missingTaskB.id in viewModel.uiState.value.selectedIds)
            collector.cancel()
        }

    @Test
    fun `exportSelectedToConfiguredLocation exports all public videos and clears selection on full success`() =
        runTest(dispatcherRule.dispatcher) {
            val sourceA = createSourceFile(byteArrayOf(1, 2))
            val sourceB = createSourceFile(byteArrayOf(3, 4))
            val taskA = libraryTestVideo(sourceA.path).copy(id = "video-1", title = "One")
            val taskB = libraryTestVideo(sourceB.path).copy(id = "video-2", title = "Two")

            val insertedDestination = Uri.parse("content://media/external/downloads/101")
            registerFakeMediaStore(insertedDestination, ByteArrayOutputStream())

            val events = AppEventBus()
            val viewModel =
                createViewModel(
                    tasks = listOf(taskA, taskB),
                    settings = RecordingSettingsRepository(AppSettings(useConfiguredDownloadLocation = true)),
                    events = events,
                )
            viewModel.selectAllVisible(listOf(taskA.id, taskB.id))
            viewModel.exportSelectedToConfiguredLocation(setOf(taskA.id, taskB.id))
            runCurrent()

            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.library_export_selected_success, listOf(2))),
                events.events.first(),
            )
            assertFalse(viewModel.isExportingSelection.value)
            val remainingSelected = viewModel.uiState.value.selectedIds
            assertTrue(remainingSelected.isEmpty())
        }

    @Test
    fun `exportSelectedToConfiguredLocation clears expired folder permission and ignores private vault`() =
        runTest(dispatcherRule.dispatcher) {
            val source = createSourceFile(byteArrayOf(5, 6))
            val task = libraryTestVideo(source.path)
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3ADownload%2FDambom"
            val settings =
                RecordingSettingsRepository(
                    AppSettings(useConfiguredDownloadLocation = true, downloadTreeUri = treeUri),
                )
            val events = AppEventBus()
            val viewModel = createViewModel(tasks = listOf(task), settings = settings, events = events)

            viewModel.setPrivateVault(true)
            viewModel.exportSelectedToConfiguredLocation(setOf(task.id))
            runCurrent()
            assertEquals(treeUri, settings.settings.value.downloadTreeUri)

            viewModel.setPrivateVault(false)
            viewModel.exportSelectedToConfiguredLocation(setOf(task.id))
            runCurrent()

            assertNull(settings.settings.value.downloadTreeUri)
            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.library_export_location_permission_expired)),
                events.events.first(),
            )
        }

    @Test
    fun `batch export skips a video moved to private during the previous copy and ignores a second request`() =
        runTest(dispatcherRule.dispatcher) {
            val first = libraryTestVideo(createSourceFile(byteArrayOf(1)).path).copy(id = "first")
            val second = libraryTestVideo(createSourceFile(byteArrayOf(2)).path).copy(id = "second")
            val tasks = listOf(first, second)
            val repository = LibraryTestDownloads(tasks)
            val output =
                object : ByteArrayOutputStream() {
                    override fun close() {
                        super.close()
                        repository.downloads.value = listOf(first, second.copy(isPrivate = true))
                    }
                }
            registerFakeMediaStore(Uri.parse("content://media/external/downloads/105"), output)
            val events = AppEventBus()
            val viewModel = createViewModel(tasks, events = events, repository = repository)

            viewModel.exportSelectedToConfiguredLocation(setOf(first.id, second.id))
            assertTrue(viewModel.isExportingSelection.value)
            viewModel.exportSelectedToConfiguredLocation(setOf(first.id))
            runCurrent()

            assertFalse(viewModel.isExportingSelection.value)
            assertArrayEquals(byteArrayOf(1), output.toByteArray())
            assertEquals(
                AppEvent.ShowSnackbar(UiText.Resource(R.string.library_export_selected_success, listOf(1))),
                events.events.first(),
            )
        }

    private fun createSourceFile(bytes: ByteArray): File =
        File
            .createTempFile("library-export-test", ".mp4", context.cacheDir)
            .apply {
                writeBytes(bytes)
                createdFiles += this
            }

    private fun registerFakeMediaStore(
        insertedDestination: Uri,
        output: ByteArrayOutputStream,
    ): FakeMediaStoreProvider =
        FakeMediaStoreProvider(insertedDestination)
            .apply {
                attachInfo(
                    context,
                    ProviderInfo().apply {
                        authority = MediaStore.AUTHORITY
                        exported = true
                    },
                )
            }.also { provider ->
                ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
                shadowOf(context.contentResolver).registerOutputStream(insertedDestination, output)
            }

    private fun createViewModel(
        tasks: List<com.comst19.dambom.core.domain.model.DownloadTask>,
        settings: SettingsRepository = RecordingSettingsRepository(AppSettings()),
        events: AppEventBus = AppEventBus(),
        session: PrivateVideoSession = PrivateVideoSession(),
        repository: LibraryTestDownloads = LibraryTestDownloads(tasks),
    ): LibraryViewModel =
        LibraryViewModel(
            repository = repository,
            settingsRepository = settings,
            navigation = SpyNavigationDispatcher(),
            savedStateHandle = SavedStateHandle(),
            fileManager =
                LibraryFileManager(
                    context = context,
                    ioDispatcher = dispatcherRule.dispatcher,
                    documents = ExportDocumentStore(context, dispatcherRule.dispatcher),
                ),
            appEventBus = events,
            playbackHistoryRepository = LibraryTestPlaybackHistory(),
            privateVideoSession = session,
            defaultDispatcher = dispatcherRule.dispatcher,
        )

    private companion object {
        const val DOCUMENTS_AUTHORITY = "com.comst19.dambom.test.library.export.documents"
    }
}

private const val METHOD_DELETE_DOCUMENT = "android:deleteDocument"
private const val EXTRA_URI = "uri"

private class RecordingSettingsRepository(
    initial: AppSettings,
) : SettingsRepository {
    override val settings = MutableStateFlow(initial)
    val downloadLocationUpdates = mutableListOf<Pair<Boolean, String?>>()

    override suspend fun setThemeMode(mode: ThemeMode) = Unit

    override suspend fun setPlaybackSpeed(speed: Float) = Unit

    override suspend fun setClipboardSuggestion(
        promptShown: Boolean,
        enabled: Boolean,
    ) = Unit

    override suspend fun setSharedLinkAutoDownload(enabled: Boolean) = Unit

    override suspend fun setSharedLinkQuality(
        quality: SharedLinkQuality,
        resolution: Int,
    ) = Unit

    override suspend fun setWifiOnlyDownloads(enabled: Boolean) = Unit

    override suspend fun setDownloadLocation(
        enabled: Boolean,
        treeUri: String?,
    ) {
        downloadLocationUpdates += enabled to treeUri
        settings.value =
            settings.value.copy(
                useConfiguredDownloadLocation = enabled,
                downloadTreeUri = treeUri,
            )
    }

    override suspend fun setAutoExportCompletedDownloads(enabled: Boolean) = Unit

    override suspend fun setContinuousPlayback(enabled: Boolean) = Unit

    override suspend fun setLibrarySort(sort: LibrarySort) = Unit
}

private class FakeLibraryDocumentsProvider : ContentProvider() {
    val deletedUris = mutableListOf<Uri>()

    override fun onCreate(): Boolean = true

    override fun call(
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle? =
        if (method == METHOD_DELETE_DOCUMENT) {
            extras?.getParcelable(EXTRA_URI, Uri::class.java)?.let(deletedUris::add)
            Bundle.EMPTY
        } else {
            super.call(method, arg, extras)
        }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String = "video/mp4"

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}

private class FakeMediaStoreProvider(
    private val insertedDestination: Uri,
) : ContentProvider() {
    var lastInsertedCollection: Uri? = null
    var lastUpdatedUri: Uri? = null
    var lastUpdatedValues: ContentValues? = null
    var deleteCalls = 0

    override fun onCreate(): Boolean = true

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri {
        lastInsertedCollection = uri
        return insertedDestination
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        lastUpdatedUri = uri
        lastUpdatedValues = values?.let(::ContentValues)
        return 1
    }

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        deleteCalls++
        return 1
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String = "video/mp4"
}
