package com.comst19.dambom.core.data.download

import com.comst19.dambom.core.database.download.DownloadTaskEntity
import com.comst19.dambom.core.domain.model.AppSettings
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.comst19.dambom.core.domain.model.DownloadTask
import com.comst19.dambom.core.domain.model.LibrarySort
import com.comst19.dambom.core.domain.model.SharedLinkQuality
import com.comst19.dambom.core.domain.model.ThemeMode
import com.comst19.dambom.core.domain.repository.DeviceVideoExporter
import com.comst19.dambom.core.domain.repository.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class CompletedDownloadAutoExporterTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun `skips when auto export is disabled or task is private or delete pending`() =
        runTest {
            val file = temporaryFolder.newFile("sample.mp4").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val exporter = RecordingDeviceVideoExporter()

            val disabledAutoExporter =
                CompletedDownloadAutoExporter(
                    settingsRepository = FakeAutoExportSettings(AppSettings(autoExportCompletedDownloads = false)),
                    exporter = exporter,
                )
            disabledAutoExporter.exportIfEnabled(taskEntity(), file, 3L)

            val enabledAutoExporter =
                CompletedDownloadAutoExporter(
                    settingsRepository = FakeAutoExportSettings(AppSettings(autoExportCompletedDownloads = true)),
                    exporter = exporter,
                )
            enabledAutoExporter.exportIfEnabled(taskEntity(isPrivate = true), file, 3L)
            enabledAutoExporter.exportIfEnabled(taskEntity(deletePending = true), file, 3L)

            assertTrue(exporter.exportedCalls.isEmpty())
        }

    @Test
    fun `exports public completed video to default location when enabled and normalizes mp4 mime`() =
        runTest {
            val file = temporaryFolder.newFile("stream.mp4").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val exporter = RecordingDeviceVideoExporter()
            val autoExporter =
                CompletedDownloadAutoExporter(
                    settingsRepository =
                        FakeAutoExportSettings(
                            AppSettings(
                                autoExportCompletedDownloads = true,
                                useConfiguredDownloadLocation = true,
                                downloadTreeUri = null,
                            ),
                        ),
                    exporter = exporter,
                )

            autoExporter.exportIfEnabled(
                taskEntity(mimeType = "application/vnd.apple.mpegurl"),
                file,
                3L,
            )

            assertEquals(1, exporter.exportedCalls.size)
            val (exportedTask, treeUri) = exporter.exportedCalls.single()
            assertEquals(null, treeUri)
            assertEquals("video/mp4", exportedTask.mimeType)
            assertEquals(file.path, exportedTask.localFilePath)
            assertEquals(DownloadStatus.COMPLETED, exportedTask.status)
        }

    @Test
    fun `completion replaces stale transfer fields and keeps original metadata`() =
        runTest {
            val file = temporaryFolder.newFile("result.MP4")
            val exporter = RecordingDeviceVideoExporter()
            val original =
                taskEntity(mimeType = "application/vnd.apple.mpegurl").copy(
                    status = DownloadStatus.QUEUED.name,
                    downloadedBytes = 1L,
                    failureReason = "NETWORK",
                    localFileName = null,
                    isFavorite = true,
                )
            CompletedDownloadAutoExporter(
                settingsRepository = FakeAutoExportSettings(AppSettings(autoExportCompletedDownloads = true)),
                exporter = exporter,
            ).exportIfEnabled(original, file, 42L)

            val task = exporter.exportedCalls.single().first
            assertEquals(DownloadStatus.COMPLETED, task.status)
            assertEquals(null, task.failureReason)
            assertEquals(file.name, task.localFileName)
            assertEquals(file.path, task.localFilePath)
            assertEquals("video/mp4", task.mimeType)
            assertEquals(42L, task.downloadedBytes)
            assertEquals(original.expectedBytes, task.expectedBytes)
            assertEquals(original.sourcePageUrl, task.sourcePageUrl)
            assertEquals(original.quality, task.quality)
            assertTrue(task.isFavorite)
        }

    @Test
    fun `exports to configured tree when grant is valid and skips when expired`() =
        runTest {
            val file = temporaryFolder.newFile("tree.mp4").apply { writeBytes(byteArrayOf(7, 8)) }
            val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AMovies"

            val expiredExporter = RecordingDeviceVideoExporter(persistedGrant = false)
            CompletedDownloadAutoExporter(
                settingsRepository =
                    FakeAutoExportSettings(
                        AppSettings(
                            autoExportCompletedDownloads = true,
                            useConfiguredDownloadLocation = true,
                            downloadTreeUri = treeUri,
                        ),
                    ),
                exporter = expiredExporter,
            ).exportIfEnabled(taskEntity(), file, 2L)
            assertTrue(expiredExporter.exportedCalls.isEmpty())

            val validExporter = RecordingDeviceVideoExporter(persistedGrant = true)
            CompletedDownloadAutoExporter(
                settingsRepository =
                    FakeAutoExportSettings(
                        AppSettings(
                            autoExportCompletedDownloads = true,
                            useConfiguredDownloadLocation = true,
                            downloadTreeUri = treeUri,
                        ),
                    ),
                exporter = validExporter,
            ).exportIfEnabled(taskEntity(), file, 2L)
            assertEquals(listOf(treeUri), validExporter.exportedCalls.map { it.second })
        }

    @Test
    fun `swallows export IOException but propagates cancellation`() =
        runTest {
            val file = temporaryFolder.newFile("fail.mp4").apply { writeBytes(byteArrayOf(9)) }
            val failingExporter = RecordingDeviceVideoExporter(failure = IOException("disk full"))
            CompletedDownloadAutoExporter(
                settingsRepository = FakeAutoExportSettings(AppSettings(autoExportCompletedDownloads = true)),
                exporter = failingExporter,
            ).exportIfEnabled(taskEntity(), file, 1L)
            assertEquals(1, failingExporter.exportedCalls.size)

            val cancellingExporter = RecordingDeviceVideoExporter(failure = CancellationException("cancelled"))
            val result =
                runCatching {
                    CompletedDownloadAutoExporter(
                        settingsRepository = FakeAutoExportSettings(AppSettings(autoExportCompletedDownloads = true)),
                        exporter = cancellingExporter,
                    ).exportIfEnabled(taskEntity(), file, 1L)
                }
            assertTrue(result.exceptionOrNull() is CancellationException)
        }

    private fun taskEntity(
        isPrivate: Boolean = false,
        deletePending: Boolean = false,
        mimeType: String? = "video/mp4",
    ) = DownloadTaskEntity(
        id = "task-1",
        url = "https://example.com/video.mp4",
        sourcePageUrl = "https://example.com",
        host = "example.com",
        title = "Sample",
        mimeType = mimeType,
        expectedBytes = 3L,
        downloadedBytes = 3L,
        quality = "1080p",
        status = DownloadStatus.COMPLETED.name,
        failureReason = null,
        retryCount = 0,
        deletePending = deletePending,
        localFileName = "sample.mp4",
        createdAtMillis = 1L,
        updatedAtMillis = 2L,
        isPrivate = isPrivate,
    )
}

private class RecordingDeviceVideoExporter(
    private val persistedGrant: Boolean = true,
    private val failure: Throwable? = null,
) : DeviceVideoExporter {
    val exportedCalls = mutableListOf<Pair<DownloadTask, String?>>()

    override suspend fun exportToConfiguredLocation(
        task: DownloadTask,
        treeUri: String?,
    ) {
        exportedCalls += task to treeUri
        failure?.let { throw it }
    }

    override suspend fun hasPersistedTreePermission(treeUri: String): Boolean = persistedGrant
}

private class FakeAutoExportSettings(
    initial: AppSettings,
) : SettingsRepository {
    override val settings = MutableStateFlow(initial)

    override suspend fun setPlaybackSpeed(speed: Float) = Unit

    override suspend fun setThemeMode(mode: ThemeMode) = Unit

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
    ) = Unit

    override suspend fun setAutoExportCompletedDownloads(enabled: Boolean) = Unit

    override suspend fun setContinuousPlayback(enabled: Boolean) = Unit

    override suspend fun setLibrarySort(sort: LibrarySort) = Unit
}
