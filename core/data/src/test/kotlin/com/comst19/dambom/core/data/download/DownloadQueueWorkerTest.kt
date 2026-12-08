package com.comst19.dambom.core.data.download

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ForegroundInfo
import androidx.work.ForegroundUpdater
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.comst19.dambom.core.database.DambomDatabase
import com.comst19.dambom.core.database.download.DownloadTaskDao
import com.comst19.dambom.core.database.download.DownloadTaskEntity
import com.comst19.dambom.core.domain.model.DownloadStatus
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@Suppress("LargeClass")
class DownloadQueueWorkerTest {
    private lateinit var context: Context
    private lateinit var database: DambomDatabase
    private lateinit var fileStore: DownloadFileStore
    private lateinit var failingServer: MockWebServer
    private lateinit var successfulServer: MockWebServer

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, DambomDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        fileStore = DownloadFileStore(context)
        ShadowStatFs.registerStats(context.filesDir.resolve("download-parts").path, 1_000_000, 1_000_000, 1_000_000)
        failingServer = MockWebServer().apply(MockWebServer::start)
        successfulServer = MockWebServer().apply(MockWebServer::start)
    }

    @After
    fun tearDown() {
        failingServer.shutdown()
        successfulServer.shutdown()
        database.close()
        context.filesDir.resolve("download-parts").deleteRecursively()
        context.filesDir.resolve("videos").deleteRecursively()
    }

    @Test
    fun `extensionless binary MP4 is identified by its file type box`() =
        runTest {
            val payload = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(12)
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/octet-stream")
                    .setBody(okio.Buffer().write(payload)),
            )
            val task = entity("signed-mp4", successfulServer.url("/signed?token=example").toString())
            database.downloadTaskDao().insert(task)

            assertEquals(ListenableWorker.Result.success(), createWorker().doWork())

            assertEquals(DownloadStatus.COMPLETED.name, database.downloadTaskDao().getById(task.id)?.status)
            assertEquals(payload.size.toLong(), fileStore.completedFile(task.id, task.url, task.mimeType).length())
        }

    @Test
    fun `extensionless binary error document is not saved as MP4`() =
        runTest {
            successfulServer.enqueue(
                MockResponse().setHeader("Content-Type", "application/octet-stream").setBody("<html>denied</html>"),
            )
            val task = entity("binary-error", successfulServer.url("/signed").toString())
            database.downloadTaskDao().insert(task)

            createWorker().doWork()

            assertEquals("UNSUPPORTED_FORMAT", database.downloadTaskDao().getById(task.id)?.failureReason)
            assertNull(database.downloadTaskDao().getById(task.id)?.localFileName)
        }

    @Test
    fun `resumed extensionless 206 validates mp4 signature from partial file and completes`() =
        runTest {
            val header = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray()
            val tail = "0123456789ab".toByteArray()
            val totalSize = header.size + tail.size
            successfulServer.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "application/octet-stream")
                    .setHeader("Content-Range", "bytes ${header.size}-${totalSize - 1}/$totalSize")
                    .setHeader("ETag", "\"v1\"")
                    .setBody(okio.Buffer().write(tail)),
            )
            val task = entity("resumed-mp4", successfulServer.url("/signed?token=resume").toString())
            database.downloadTaskDao().insert(task)
            fileStore.partialFile(task.id).writeBytes(header)
            fileStore.partialValidatorFile(task.id).writeText("\"v1\"")

            assertEquals(ListenableWorker.Result.success(), createWorker().doWork())

            val saved = database.downloadTaskDao().getById(task.id)
            assertEquals(DownloadStatus.COMPLETED.name, saved?.status)
            assertEquals(
                (header + tail).toList(),
                fileStore.completedFile(task.id, task.url, task.mimeType).readBytes().toList(),
            )
        }

    @Test
    fun `partial mp4 signature read failure is classified as storage failure without network retry`() =
        runTest {
            val header = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray()
            val tail = "tail".toByteArray()
            val totalSize = header.size + tail.size
            val task = entity("unreadable-partial-mp4", successfulServer.url("/signed?token=broken").toString())
            database.downloadTaskDao().insert(task)
            val partialFile = fileStore.partialFile(task.id)
            partialFile.writeBytes(header)
            fileStore.partialValidatorFile(task.id).writeText("\"v1\"")
            var observedRange: String? = null
            var deletedBeforeResponse = false
            successfulServer.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        observedRange = request.getHeader("Range")
                        deletedBeforeResponse = partialFile.delete()
                        return MockResponse()
                            .setResponseCode(206)
                            .setHeader("Content-Type", "application/octet-stream")
                            .setHeader("Content-Range", "bytes ${header.size}-${totalSize - 1}/$totalSize")
                            .setHeader("ETag", "\"v1\"")
                            .setBody(okio.Buffer().write(tail))
                    }
                }

            assertEquals(ListenableWorker.Result.success(), createWorker().doWork())

            assertEquals("bytes=${header.size}-", observedRange)
            assertTrue(deletedBeforeResponse)
            val saved = database.downloadTaskDao().getById(task.id)
            assertEquals(DownloadStatus.FAILED.name, saved?.status)
            assertEquals("STORAGE", saved?.failureReason)
            assertEquals(0, saved?.retryCount)
            assertEquals(1, successfulServer.requestCount)
            assertFalse(partialFile.exists())
        }

    @Test
    fun `no content response fails without completing a file`() =
        runTest {
            assertEmptyResponseRejected("empty-204", MockResponse().setResponseCode(204))
        }

    @Test
    fun `empty successful response fails without completing a file`() =
        runTest {
            assertEmptyResponseRejected("empty-200", MockResponse().setBody(""))
        }

    @Test
    fun `empty unknown length response fails without completing a file`() =
        runTest {
            assertEmptyResponseRejected("empty-chunked", MockResponse().setChunkedBody("", 1))
        }

    @Test
    fun `empty recovered file is replaced by a successful download`() =
        runTest {
            successfulServer.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("video"))
            val task = entity("empty-recovered", successfulServer.url("/video.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val recoveredFile = fileStore.completedFile(task.id, task.url, task.mimeType)
            recoveredFile.writeText("")

            assertEquals(ListenableWorker.Result.success(), createWorker().doWork())

            val saved = dao.getById(task.id)
            assertEquals(DownloadStatus.COMPLETED.name, saved?.status)
            assertNull(saved?.failureReason)
            assertEquals(0, saved?.retryCount)
            assertEquals(recoveredFile.name, saved?.localFileName)
            assertEquals(true, recoveredFile.isFile)
            assertEquals("video", recoveredFile.readText())
            assertEquals(1, successfulServer.requestCount)
        }

    @Test
    fun `empty response preserves an empty recovery file for later retry`() =
        runTest {
            successfulServer.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody(""))
            val task = entity("empty-recovery-response", successfulServer.url("/video.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val recoveredFile = fileStore.completedFile(task.id, task.url, task.mimeType)
            recoveredFile.writeText("")

            assertEquals(ListenableWorker.Result.success(), createWorker().doWork())

            val saved = dao.getById(task.id)
            assertEquals(DownloadStatus.FAILED.name, saved?.status)
            assertEquals("SERVER", saved?.failureReason)
            assertEquals(0, saved?.retryCount)
            assertNull(saved?.localFileName)
            assertEquals(true, recoveredFile.isFile)
            assertEquals(0L, recoveredFile.length())
            assertEquals(1, successfulServer.requestCount)
        }

    @Test
    fun `space failure preserves partial and validator for a later retry`() =
        runTest {
            repeat(2) {
                successfulServer.enqueue(
                    MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Type", "video/mp4")
                        .setHeader("Content-Range", "bytes 3-5/6")
                        .setHeader("ETag", "\"v1\"")
                        .setBody("new"),
                )
            }
            val task = entity("space-retry", successfulServer.url("/video.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            fileStore.partialFile(task.id).writeText("old")
            fileStore.partialValidatorFile(task.id).writeText("\"v1\"")
            val path = context.filesDir.resolve("download-parts").path
            ShadowStatFs.registerStats(path, 1, 0, 0)

            createWorker().doWork()

            assertEquals("old", fileStore.partialFile(task.id).readText())
            assertEquals("\"v1\"", fileStore.partialValidatorFile(task.id).readText())
            assertEquals("INSUFFICIENT_STORAGE", dao.getById(task.id)?.failureReason)
            ShadowStatFs.registerStats(path, 1_000_000, 1_000_000, 1_000_000)
            dao.retry(task.id, 2L)

            createWorker().doWork()

            assertEquals(DownloadStatus.COMPLETED.name, dao.getById(task.id)?.status)
            assertEquals("oldnew", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
            repeat(2) {
                val request = successfulServer.takeRequest()
                assertEquals("bytes=3-", request.getHeader("Range"))
                assertEquals("\"v1\"", request.getHeader("If-Range"))
            }
        }

    @Test
    fun `replacement truncates stale partial before checking remaining space`() =
        runTest {
            successfulServer.enqueue(
                MockResponse().setHeader("Content-Type", "video/mp4").setHeader("ETag", "\"v2\"").setBody("new"),
            )
            val task = entity("reclaim-space", successfulServer.url("/video.mp4").toString())
            database.downloadTaskDao().insert(task)
            fileStore.partialFile(task.id).writeText("old-generation")
            fileStore.partialValidatorFile(task.id).writeText("\"v1\"")
            ShadowStatFs.registerStats(context.filesDir.resolve("download-parts").path, 1, 0, 0)

            createWorker().doWork()

            assertEquals(0L, fileStore.partialFile(task.id).length())
            assertFalse(fileStore.partialValidatorFile(task.id).exists())
            assertEquals("INSUFFICIENT_STORAGE", database.downloadTaskDao().getById(task.id)?.failureReason)
        }

    @Test
    fun `unknown length transfer stops when storage drops after opening`() =
        runTest {
            successfulServer.enqueue(
                MockResponse().setHeader("Content-Type", "video/mp4").setChunkedBody("video", 2),
            )
            val task = entity("space-drops", successfulServer.url("/video.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val lowSpaceDao =
                object : DownloadTaskDao by dao {
                    override suspend fun updateProgress(
                        id: String,
                        downloadedBytes: Long,
                        expectedBytes: Long?,
                        updatedAtMillis: Long,
                    ): Int {
                        ShadowStatFs.registerStats(context.filesDir.resolve("download-parts").path, 1, 0, 0)
                        return dao.updateProgress(id, downloadedBytes, expectedBytes, updatedAtMillis)
                    }
                }

            createWorker(dao = lowSpaceDao).doWork()

            val saved = dao.getById(task.id)
            assertEquals("INSUFFICIENT_STORAGE", saved?.failureReason)
            assertEquals(DownloadStatus.FAILED.name, saved?.status)
            assertEquals(0, saved?.retryCount)
            assertEquals(0L, fileStore.partialFile(task.id).length())
        }

    @Test
    fun `replacement response clears old bytes before publishing new validator`() =
        runTest {
            successfulServer.enqueue(
                MockResponse().setHeader("Content-Type", "video/mp4").setHeader("ETag", "\"v2\"").setBody("new"),
            )
            val task = entity("replacement-order", successfulServer.url("/video.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            fileStore.partialFile(task.id).writeText("old-generation")
            fileStore.partialValidatorFile(task.id).writeText("\"v1\"")
            var checked = false
            val checkpointDao =
                object : DownloadTaskDao by dao {
                    override suspend fun updateProgress(
                        id: String,
                        downloadedBytes: Long,
                        expectedBytes: Long?,
                        updatedAtMillis: Long,
                    ): Int {
                        assertEquals(0L, fileStore.partialFile(id).length())
                        assertEquals("\"v2\"", fileStore.partialValidatorFile(id).readText())
                        checked = true
                        dao.pause(id, updatedAtMillis)
                        return 0
                    }
                }

            createWorker(dao = checkpointDao).doWork()

            assertEquals(true, checked)
            assertEquals(DownloadStatus.PAUSED.name, dao.getById(task.id)?.status)
            assertEquals("\"v1\"", successfulServer.takeRequest().getHeader("If-Range"))
        }

    @Test
    fun `file open failure is storage failure without network retry`() =
        runTest {
            successfulServer.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("video"))
            val task = entity("storage-error", successfulServer.url("/video.mp4").toString())
            database.downloadTaskDao().insert(task)
            fileStore.partialFile(task.id).mkdirs()
            fileStore.partialValidatorFile(task.id).writeText("\"v1\"")

            val result = createWorker().doWork()

            val saved = database.downloadTaskDao().getById(task.id)
            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(DownloadStatus.FAILED.name, saved?.status)
            assertEquals("STORAGE", saved?.failureReason)
            assertEquals(0, saved?.retryCount)
        }

    @Test
    fun `pause between rename and completion preserves the finished file for resume`() =
        runTest {
            successfulServer.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("video"))
            val task = entity("finish-pause", successfulServer.url("/finish.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val pausingDao =
                object : DownloadTaskDao by dao {
                    override suspend fun markCompleted(
                        id: String,
                        downloadedBytes: Long,
                        localFileName: String,
                        updatedAtMillis: Long,
                    ): Int {
                        dao.pause(id, updatedAtMillis)
                        return dao.markCompleted(id, downloadedBytes, localFileName, updatedAtMillis)
                    }
                }
            createWorker(dao = pausingDao).doWork()
            assertEquals(DownloadStatus.PAUSED.name, dao.getById(task.id)?.status)
            assertEquals("video", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
            dao.queueAgain(task.id, 3L)
            withContext(Dispatchers.IO) { withTimeout(2_000L) { createWorker().doWork() } }
            assertEquals(DownloadStatus.COMPLETED.name, dao.getById(task.id)?.status)
            assertEquals(1, successfulServer.requestCount)
        }

    @Test
    fun `recovery finalizes a renamed file without downloading it again`() =
        runTest {
            val task =
                entity("renamed", successfulServer.url("/renamed.mp4").toString())
                    .copy(status = DownloadStatus.DOWNLOADING.name)
            database.downloadTaskDao().insert(task)
            fileStore.completedFile(task.id, task.url, task.mimeType).writeText("complete video")
            successfulServer.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("replacement"))
            createWorker().doWork()
            assertEquals("complete video", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
            assertEquals(0, successfulServer.requestCount)
        }

    @Test
    fun `recovery finds a file renamed with the old extension before completion was recorded`() =
        runTest {
            val url = successfulServer.url("/video.webm#player").toString()
            val task = entity("legacy-rename", url).copy(status = DownloadStatus.DOWNLOADING.name, mimeType = null)
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val expected = fileStore.completedFile(task.id, url, null)
            val legacy = expected.resolveSibling("${task.id}.mp4").apply { writeText("complete video") }
            successfulServer.enqueue(MockResponse().setHeader("Content-Type", "video/webm").setBody("replacement"))

            createWorker().doWork()

            assertEquals(DownloadStatus.COMPLETED.name, dao.getById(task.id)?.status)
            assertEquals("${task.id}.webm", dao.getById(task.id)?.localFileName)
            assertEquals("complete video", expected.readText())
            assertFalse(legacy.exists())
            assertEquals(0, successfulServer.requestCount)
        }

    @Test
    fun `pause interrupts stalled headers without counting a network failure`() =
        runTest {
            successfulServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val task = entity("stalled", successfulServer.url("/stalled.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val work = async(Dispatchers.IO) { createWorker().doWork() }
            assertNotNull(successfulServer.takeRequest(2L, TimeUnit.SECONDS))
            dao.pause(task.id, 2L)
            withContext(Dispatchers.IO) { withTimeout(2_000L) { work.await() } }
            assertEquals(DownloadStatus.PAUSED.name, dao.getById(task.id)?.status)
            assertEquals(0, dao.getById(task.id)?.retryCount)
        }

    @Test
    fun `pause interrupts a stalled body and preserves its partial data`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("ETag", "\"v1\"")
                    .setBody("v".repeat(32 * 1024))
                    .throttleBody(8192, 3L, TimeUnit.SECONDS),
            )
            val task = entity("stalled-body", successfulServer.url("/stalled-body.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val work = async(Dispatchers.IO) { createWorker().doWork() }
            awaitCondition { fileStore.partialFile(task.id).length() >= 8192L }
            dao.pause(task.id, 2L)
            withContext(Dispatchers.IO) { withTimeout(2_000L) { work.await() } }
            assertEquals(8192L, fileStore.partialFile(task.id).length())
            assertEquals(DownloadStatus.PAUSED.name, dao.getById(task.id)?.status)
            assertEquals(0, dao.getById(task.id)?.retryCount)
        }

    @Test
    fun `retryable failure does not cancel an unrelated download`() =
        runTest {
            failingServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("video")
                    .throttleBody(1L, 50L, TimeUnit.MILLISECONDS),
            )
            val dao = database.downloadTaskDao()
            dao.insert(entity("failed", failingServer.url("/failed.mp4").toString()))
            dao.insert(entity("successful", successfulServer.url("/successful.mp4").toString()))

            createWorker().doWork()

            assertEquals(DownloadStatus.COMPLETED.name, dao.getById("successful")?.status)
            assertEquals("video", fileStore.completedFile("successful", "successful.mp4", "video/mp4").readText())
        }

    @Test
    fun `task inserted while another download is running fills the free slot`() =
        runTest {
            successfulServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            failingServer.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("video"))
            val dao = database.downloadTaskDao()
            val first = entity("first-running", successfulServer.url("/first.mp4").toString())
            val second = entity("second-late", failingServer.url("/second.mp4").toString())
            dao.insert(first)
            val work = async(Dispatchers.IO) { createWorker().doWork() }
            assertNotNull(successfulServer.takeRequest(2L, TimeUnit.SECONDS))

            dao.insert(second)

            assertNotNull(failingServer.takeRequest(2L, TimeUnit.SECONDS))
            assertEquals(DownloadStatus.DOWNLOADING.name, dao.getById(first.id)?.status)
            dao.pause(first.id, 2L)
            withContext(Dispatchers.IO) { withTimeout(2_000L) { work.await() } }
            assertEquals(DownloadStatus.COMPLETED.name, dao.getById(second.id)?.status)
        }

    @Test
    fun `progress updates do not wake the queue or restart the running download`() =
        runTest {
            successfulServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val delegate = database.downloadTaskDao()
            val task = entity("progress-only", successfulServer.url("/progress.mp4").toString())
            delegate.insert(task)
            var queuedReadCount = 0
            val countingDao =
                object : DownloadTaskDao by delegate {
                    override suspend fun getQueued(): List<DownloadTaskEntity> {
                        queuedReadCount++
                        return delegate.getQueued()
                    }
                }
            val work = async(Dispatchers.IO) { createWorker(dao = countingDao).doWork() }
            assertNotNull(successfulServer.takeRequest(2L, TimeUnit.SECONDS))
            awaitCondition { delegate.getById(task.id)?.status == DownloadStatus.DOWNLOADING.name }
            delay(200L)
            val queuedReadsAfterStart = queuedReadCount

            repeat(3) { index -> delegate.updateProgress(task.id, index.toLong(), null, index.toLong() + 2L) }
            delay(200L)

            assertEquals(1, successfulServer.requestCount)
            assertEquals(queuedReadsAfterStart, queuedReadCount)
            assertNull(successfulServer.takeRequest(100L, TimeUnit.MILLISECONDS))
            delegate.pause(task.id, 10L)
            withContext(Dispatchers.IO) { withTimeout(2_000L) { work.await() } }
        }

    @Test
    fun `live queue keeps two per host and three global download limits`() =
        runTest {
            repeat(3) { successfulServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
            failingServer.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("other"))
            val dao = database.downloadTaskDao()
            val first = entity("same-1", successfulServer.url("/same-1.mp4").toString())
            val second = entity("same-2", successfulServer.url("/same-2.mp4").toString())
            dao.insert(first)
            dao.insert(second)
            val work = async(Dispatchers.IO) { createWorker().doWork() }
            assertNotNull(successfulServer.takeRequest(2L, TimeUnit.SECONDS))
            assertNotNull(successfulServer.takeRequest(2L, TimeUnit.SECONDS))

            val third = entity("same-3", successfulServer.url("/same-3.mp4").toString())
            val other = entity("other-host", failingServer.url("/other.mp4").toString()).copy(host = "other.example")
            dao.insert(third)
            dao.insert(other)

            assertNotNull(failingServer.takeRequest(2L, TimeUnit.SECONDS))
            assertNull(successfulServer.takeRequest(200L, TimeUnit.MILLISECONDS))
            assertEquals(DownloadStatus.QUEUED.name, dao.getById(third.id)?.status)
            dao.pauseAll(2L)
            withContext(Dispatchers.IO) { withTimeout(2_000L) { work.await() } }
        }

    @Test
    fun `new task remains retryable when WorkManager attempt count is already two`() =
        runTest {
            failingServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            val task = entity("fresh", failingServer.url("/fresh.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)

            val result = createWorker(runAttemptCount = 2).doWork()

            assertEquals(ListenableWorker.Result.retry(), result)
            assertEquals(DownloadStatus.QUEUED.name, dao.getById(task.id)?.status)
            assertEquals(1, dao.getById(task.id)?.retryCount)
        }

    @Test
    fun `network retry budgets are independent per task`() =
        runTest {
            repeat(6) {
                failingServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            }
            val dao = database.downloadTaskDao()
            val first = entity("first", failingServer.url("/first.mp4").toString())
            val second = entity("second", failingServer.url("/second.mp4").toString())
            dao.insert(first)
            dao.insert(second)

            repeat(2) {
                assertEquals(ListenableWorker.Result.retry(), createWorker().doWork())
                assertEquals(1 + it, dao.getById(first.id)?.retryCount)
                assertEquals(1 + it, dao.getById(second.id)?.retryCount)
            }

            assertEquals(ListenableWorker.Result.success(), createWorker().doWork())
            assertEquals(DownloadStatus.FAILED.name, dao.getById(first.id)?.status)
            assertEquals(DownloadStatus.FAILED.name, dao.getById(second.id)?.status)
            assertEquals(3, dao.getById(first.id)?.retryCount)
            assertEquals(3, dao.getById(second.id)?.retryCount)
        }

    @Test
    fun `foreground state only changes for a displayed title or progress change`() {
        val initial = foregroundNotificationState("title", 100L, 1_000L)

        assertEquals(initial, foregroundNotificationState("title", 109L, 1_000L))
        assertFalse(initial == foregroundNotificationState("renamed", 109L, 1_000L))
        assertFalse(initial == foregroundNotificationState("title", 110L, 1_000L))
    }

    @Test
    fun `mismatched content range restarts instead of appending corrupt bytes`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Range", "bytes 0-2/3")
                    .setBody("new"),
            )
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("new"),
            )
            val task = entity("range", successfulServer.url("/range.mp4").toString())
            database.downloadTaskDao().insert(task)
            fileStore.partialFile(task.id).writeText("old")
            fileStore.partialFile(task.id).resolveSibling("${task.id}.part.validator").writeText("\"v1\"")

            createWorker().doWork()

            assertEquals("new", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
            assertEquals(2, successfulServer.requestCount)
        }

    @Test
    fun `range not satisfiable restarts without range headers and completes with fresh file`() =
        runTest {
            successfulServer.enqueue(MockResponse().setResponseCode(416))
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("ETag", "\"v2\"")
                    .setBody("fresh-video"),
            )
            val task = entity("range-416", successfulServer.url("/range-416.mp4").toString())
            database.downloadTaskDao().insert(task)
            fileStore.partialFile(task.id).writeText("stale-bytes")
            fileStore.partialValidatorFile(task.id).writeText("\"v1\"")

            assertEquals(ListenableWorker.Result.success(), createWorker().doWork())

            val firstRequest = successfulServer.takeRequest()
            assertEquals("bytes=11-", firstRequest.getHeader("Range"))
            assertEquals("\"v1\"", firstRequest.getHeader("If-Range"))
            val secondRequest = successfulServer.takeRequest()
            assertEquals(null, secondRequest.getHeader("Range"))
            assertEquals(null, secondRequest.getHeader("If-Range"))
            assertEquals("fresh-video", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
            assertFalse(fileStore.partialFile(task.id).exists())
            assertFalse(fileStore.partialValidatorFile(task.id).exists())
        }

    @Test
    fun `resumed download sends the saved validator with if range`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("new"),
            )
            val task = entity("validator", successfulServer.url("/validator.mp4").toString())
            database.downloadTaskDao().insert(task)
            fileStore.partialFile(task.id).writeText("old")
            fileStore.partialFile(task.id).resolveSibling("${task.id}.part.validator").writeText("\"v1\"")

            createWorker().doWork()

            assertEquals("\"v1\"", successfulServer.takeRequest().getHeader("If-Range"))
            assertEquals("new", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
        }

    @Test
    fun `weak saved validator restarts without if range`() =
        runTest {
            successfulServer.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("new"))
            val task = entity("weak-validator", successfulServer.url("/weak.mp4").toString())
            database.downloadTaskDao().insert(task)
            fileStore.partialFile(task.id).writeText("old")
            fileStore.partialValidatorFile(task.id).writeText("W/\"v1\"")
            createWorker().doWork()
            val request = successfulServer.takeRequest()
            assertEquals(null, request.getHeader("If-Range"))
            assertEquals(null, request.getHeader("Range"))
            assertEquals("new", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
        }

    @Test
    fun `interrupted weak etag response restarts without combining file generations`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("ETag", "W/\"v1\"")
                    .setHeader("Last-Modified", "Wed, 21 Oct 2015 07:28:00 GMT")
                    .setBody("abcdef")
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            )
            successfulServer.enqueue(MockResponse().setHeader("Content-Type", "video/mp4").setBody("replacement"))
            val task = entity("weak-interrupted", successfulServer.url("/weak.mp4").toString())
            database.downloadTaskDao().insert(task)
            assertEquals(ListenableWorker.Result.retry(), createWorker().doWork())
            assertFalse(fileStore.partialValidatorFile(task.id).exists())
            createWorker().doWork()
            successfulServer.takeRequest()
            val request = successfulServer.takeRequest()
            assertEquals(null, request.getHeader("If-Range"))
            assertEquals(null, request.getHeader("Range"))
            assertEquals("replacement", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
        }

    @Test
    fun `blank etag on interrupted 206 clears saved validator and restarts without range headers`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setResponseCode(206)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Range", "bytes 3-8/9")
                    .setHeader("ETag", "")
                    .setBody("abcdef")
                    .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
            )
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("replacement"),
            )
            val task = entity("blank-etag-206", successfulServer.url("/blank-etag.mp4").toString())
            database.downloadTaskDao().insert(task)
            fileStore.partialFile(task.id).writeText("old")
            fileStore.partialValidatorFile(task.id).writeText("\"v1\"")

            assertEquals(ListenableWorker.Result.retry(), createWorker().doWork())
            assertEquals(ListenableWorker.Result.success(), createWorker().doWork())

            val firstRequest = successfulServer.takeRequest()
            assertEquals("bytes=3-", firstRequest.getHeader("Range"))
            assertEquals("\"v1\"", firstRequest.getHeader("If-Range"))
            val secondRequest = successfulServer.takeRequest()
            assertEquals(null, secondRequest.getHeader("Range"))
            assertEquals(null, secondRequest.getHeader("If-Range"))
            assertEquals("replacement", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
        }

    @Test
    fun `html at a video url is never completed`() =
        runTest {
            successfulServer.enqueue(
                MockResponse().setHeader("Content-Type", "text/html").setBody("<html>login</html>"),
            )
            val task = entity("html-video", successfulServer.url("/login.mp4").toString())
            database.downloadTaskDao().insert(task)
            createWorker().doWork()
            assertEquals(DownloadStatus.FAILED.name, database.downloadTaskDao().getById(task.id)?.status)
            assertFalse(fileStore.completedFile(task.id, task.url, task.mimeType).exists())
        }

    @Test
    fun `binary prefix is not JSON solely because its first byte is a bracket`() =
        runTest {
            for (first in listOf('{', '[')) {
                val payload = "$first\u0000\u0000\u0018mdat\u0000\u0001\u0002\u0003"
                successfulServer.enqueue(
                    MockResponse().setHeader("Content-Type", "application/octet-stream").setBody(payload),
                )
                val task =
                    entity("binary-${first.code}", successfulServer.url("/binary.mp4?first=${first.code}").toString())
                database.downloadTaskDao().insert(task)

                createWorker().doWork()

                assertEquals(DownloadStatus.COMPLETED.name, database.downloadTaskDao().getById(task.id)?.status)
                assertEquals(payload, fileStore.completedFile(task.id, task.url, task.mimeType).readText())
            }
        }

    @Test
    fun `mislabelled error documents are rejected and octet stream video is preserved`() =
        runTest {
            val payloads = listOf(" \n<!DOCTYPE html><html>login</html>", "{\"error\":\"denied\"}")
            payloads.forEachIndexed { index, payload ->
                successfulServer.enqueue(
                    MockResponse().setHeader("Content-Type", "application/octet-stream").setBody(payload),
                )
                val task = entity("error-$index", successfulServer.url("/error-$index.mp4").toString())
                database.downloadTaskDao().insert(task)
                createWorker().doWork()
                assertEquals(DownloadStatus.FAILED.name, database.downloadTaskDao().getById(task.id)?.status)
                assertFalse(fileStore.completedFile(task.id, task.url, task.mimeType).exists())
            }
            repeat(payloads.size) { successfulServer.takeRequest() }
            val payload = "\u0000\u0000\u0000\u0018ftypisom\u0000\u0000\u0000\u0000isomiso2"
            listOf("/video.mp4", "/video.MP4#player").forEachIndexed { index, path ->
                successfulServer.enqueue(
                    MockResponse().setHeader("Content-Type", "application/octet-stream").setBody(payload),
                )
                val task = entity("octet-video-$index", successfulServer.url(path).toString())
                database.downloadTaskDao().insert(task)
                assertEquals(ListenableWorker.Result.success(), createWorker().doWork())
                val saved = database.downloadTaskDao().getById(task.id)
                assertEquals(DownloadStatus.COMPLETED.name, saved?.status)
                assertNull(saved?.failureReason)
                assertEquals(payload.length.toLong(), saved?.downloadedBytes)
                assertEquals(payload, fileStore.completedFile(task.id, task.url, task.mimeType).readText())
                assertEquals(path.substringBefore('#'), successfulServer.takeRequest().path)
            }
        }

    @Test
    fun `quick resume stops the previous transfer and continues from its partial file`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("ETag", "\"v1\"")
                    .setBody("v".repeat(2 * 1024 * 1024))
                    .throttleBody(64 * 1024L, 50L, TimeUnit.MILLISECONDS),
            )
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("resumed"),
            )
            val task = entity("quick-resume", successfulServer.url("/quick-resume.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val pauseObserved = CompletableDeferred<Unit>()
            val resumeQueued = CompletableDeferred<Unit>()
            val observingDao =
                object : DownloadTaskDao by dao {
                    override suspend fun getById(id: String): DownloadTaskEntity? =
                        dao.getById(id).also { row ->
                            if (row?.status == DownloadStatus.PAUSED.name) {
                                pauseObserved.complete(Unit)
                                resumeQueued.await()
                            }
                        }

                    override fun observeTransferStatus(id: String) =
                        dao.observeTransferStatus(id).onEach { status ->
                            if (status == DownloadStatus.PAUSED.name) {
                                pauseObserved.complete(Unit)
                                resumeQueued.await()
                            }
                        }
                }
            val work = async(Dispatchers.IO) { createWorker(dao = observingDao).doWork() }
            try {
                awaitCondition {
                    dao.getById(task.id)?.status == DownloadStatus.DOWNLOADING.name &&
                        fileStore.partialFile(task.id).length() >= 128 * 1024L
                }
                assertNotNull(successfulServer.takeRequest(2L, TimeUnit.SECONDS))

                dao.pause(task.id, 2L)
                withContext(Dispatchers.IO) { withTimeout(2_000L) { pauseObserved.await() } }
                dao.queueAgain(task.id, 3L)
                resumeQueued.complete(Unit)
                withContext(Dispatchers.IO) { withTimeout(5_000L) { work.await() } }

                val resumedRequest = successfulServer.takeRequest(2L, TimeUnit.SECONDS)
                assertNotNull("Pause and resume must issue another request", resumedRequest)
                val range = requireNotNull(resumedRequest).getHeader("Range")
                assertNotNull(range)
                val resumedAt = requireNotNull(range).removePrefix("bytes=").removeSuffix("-").toLong()
                assertEquals(true, resumedAt in 1 until 2 * 1024 * 1024L)
                assertEquals("\"v1\"", resumedRequest.getHeader("If-Range"))
                assertEquals(DownloadStatus.COMPLETED.name, dao.getById(task.id)?.status)
                assertEquals("resumed", fileStore.completedFile(task.id, task.url, task.mimeType).readText())
            } finally {
                resumeQueued.complete(Unit)
                work.cancel()
            }
        }

    @Test
    fun `cancelling before the response body removes the late partial file`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setHeadersDelay(500L, TimeUnit.MILLISECONDS)
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("video"),
            )
            val task = entity("cancelled", successfulServer.url("/cancelled.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val work = async(Dispatchers.IO) { createWorker().doWork() }
            assertNotNull(successfulServer.takeRequest(2L, TimeUnit.SECONDS))

            dao.delete(task.id)
            fileStore.clearPartial(task.id)
            work.await()

            assertFalse(fileStore.partialFile(task.id).exists())
            assertFalse(fileStore.partialValidatorFile(task.id).exists())
        }

    @Test
    fun `pending deletion stops transfer without competing for file cleanup`() =
        runTest {
            successfulServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val task = entity("delete-owner", successfulServer.url("/delete-owner.mp4").toString())
            val dao = database.downloadTaskDao()
            val trackingFileStore = TrackingDownloadFileStore(context)
            dao.insert(task)
            val work = async(Dispatchers.IO) { createWorker(fileStore = trackingFileStore).doWork() }
            assertNotNull(successfulServer.takeRequest(2L, TimeUnit.SECONDS))

            assertEquals(1, dao.claimForDeletion(task.id, 2L))
            trackingFileStore.delete(task.id, trackingFileStore.completedFile(task.id, task.url, task.mimeType).name)
            withContext(Dispatchers.IO) { withTimeout(2_000L) { work.await() } }

            assertEquals(1, trackingFileStore.deleteCount.get())
            assertEquals(true, dao.getById(task.id)?.deletePending)
            assertEquals(DownloadStatus.DOWNLOADING.name, dao.getById(task.id)?.status)
        }

    private suspend fun assertEmptyResponseRejected(
        id: String,
        response: MockResponse,
    ) {
        successfulServer.enqueue(response.setHeader("Content-Type", "video/mp4"))
        val task = entity(id, successfulServer.url("/video.mp4").toString())
        val dao = database.downloadTaskDao()
        dao.insert(task)

        assertEquals(ListenableWorker.Result.success(), createWorker().doWork())

        val saved = dao.getById(task.id)
        assertEquals(DownloadStatus.FAILED.name, saved?.status)
        assertEquals("SERVER", saved?.failureReason)
        assertEquals(0, saved?.retryCount)
        assertNull(saved?.localFileName)
        assertFalse(fileStore.completedFile(task.id, task.url, task.mimeType).exists())
    }

    @Test
    fun `initial foreground denial retries without touching queue or issuing http requests`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("video-content"),
            )
            val queued = entity("fgs-denied-queued", successfulServer.url("/queued.mp4").toString())
            val active =
                entity("fgs-denied-active", successfulServer.url("/active.mp4").toString())
                    .copy(status = DownloadStatus.DOWNLOADING.name)
            val dao = database.downloadTaskDao()
            dao.insert(queued)
            dao.insert(active)
            val foregroundCalls = AtomicInteger(0)
            val failingForegroundUpdater =
                ForegroundUpdater { _, _, _: ForegroundInfo ->
                    foregroundCalls.incrementAndGet()
                    Futures.immediateFailedFuture<Void>(
                        ForegroundServiceStartNotAllowedException("Background foreground start denied"),
                    )
                }

            val result = createWorker(foregroundUpdater = failingForegroundUpdater).doWork()

            assertEquals(ListenableWorker.Result.retry(), result)
            assertEquals(0, successfulServer.requestCount)
            assertEquals(1, foregroundCalls.get())
            assertEquals(DownloadStatus.QUEUED.name, dao.getById(queued.id)?.status)
            assertEquals(DownloadStatus.DOWNLOADING.name, dao.getById(active.id)?.status)
        }

    @Test
    fun `initial non-denial IllegalStateException is rethrown without modifying queue`() =
        runTest {
            val queued = entity("fgs-ise-queued", successfulServer.url("/queued.mp4").toString())
            val active =
                entity("fgs-ise-active", successfulServer.url("/active.mp4").toString())
                    .copy(status = DownloadStatus.DOWNLOADING.name)
            val dao = database.downloadTaskDao()
            dao.insert(queued)
            dao.insert(active)
            val failingForegroundUpdater =
                ForegroundUpdater { _, _, _: ForegroundInfo ->
                    Futures.immediateFailedFuture<Void>(IllegalStateException("WorkSpec is finished"))
                }

            val thrown =
                runCatching { createWorker(foregroundUpdater = failingForegroundUpdater).doWork() }
                    .exceptionOrNull()

            assertEquals(IllegalStateException::class.java, thrown?.javaClass)
            assertEquals(0, successfulServer.requestCount)
            assertEquals(DownloadStatus.QUEUED.name, dao.getById(queued.id)?.status)
            assertEquals(DownloadStatus.DOWNLOADING.name, dao.getById(active.id)?.status)
        }

    @Test
    fun `progress foreground denial after promotion finishes download without repeated calls`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("video-content"),
            )
            val task = entity("fgs-update-denied", successfulServer.url("/video.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val foregroundCalls = AtomicInteger(0)
            val updater =
                ForegroundUpdater { _, _, _: ForegroundInfo ->
                    if (foregroundCalls.incrementAndGet() == 1) {
                        Futures.immediateFuture(null)
                    } else {
                        Futures.immediateFailedFuture<Void>(
                            ForegroundServiceStartNotAllowedException("Progress update denied"),
                        )
                    }
                }

            val result = createWorker(foregroundUpdater = updater).doWork()

            assertEquals(ListenableWorker.Result.success(), result)
            assertEquals(DownloadStatus.COMPLETED.name, dao.getById(task.id)?.status)
            assertEquals(2, foregroundCalls.get())
        }

    @Test
    fun `non-denial IllegalStateException during progress foreground update is rethrown`() =
        runTest {
            successfulServer.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "video/mp4")
                    .setBody("video-content"),
            )
            val task = entity("fgs-update-ise", successfulServer.url("/video.mp4").toString())
            val dao = database.downloadTaskDao()
            dao.insert(task)
            val foregroundCalls = AtomicInteger(0)
            val updater =
                ForegroundUpdater { _, _, _: ForegroundInfo ->
                    if (foregroundCalls.incrementAndGet() == 1) {
                        Futures.immediateFuture(null)
                    } else {
                        Futures.immediateFailedFuture<Void>(IllegalStateException("WorkSpec replaced"))
                    }
                }

            val thrown =
                runCatching { createWorker(foregroundUpdater = updater).doWork() }
                    .exceptionOrNull()

            assertEquals(IllegalStateException::class.java, thrown?.javaClass)
            assertEquals("WorkSpec replaced", thrown?.message)
            assertEquals(DownloadStatus.QUEUED.name, dao.getById(task.id)?.status)
        }

    @Test
    fun `cancellation during foreground promotion is rethrown`() =
        runTest {
            val task = entity("fgs-cancelled", successfulServer.url("/video.mp4").toString())
            database.downloadTaskDao().insert(task)
            val cancellingForegroundUpdater =
                ForegroundUpdater { _, _, _: ForegroundInfo ->
                    Futures.immediateCancelledFuture()
                }

            val cancelled =
                try {
                    createWorker(foregroundUpdater = cancellingForegroundUpdater).doWork()
                    false
                } catch (_: CancellationException) {
                    true
                }

            assertEquals(true, cancelled)
        }

    private fun createWorker(
        runAttemptCount: Int = 0,
        dao: DownloadTaskDao = database.downloadTaskDao(),
        fileStore: DownloadFileStore = this.fileStore,
        foregroundUpdater: ForegroundUpdater? = null,
    ): DownloadQueueWorker =
        TestListenableWorkerBuilder<DownloadQueueWorker>(context, runAttemptCount = runAttemptCount)
            .apply {
                if (foregroundUpdater != null) setForegroundUpdater(foregroundUpdater)
            }.setWorkerFactory(
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ): ListenableWorker =
                        DownloadQueueWorker(
                            appContext = appContext,
                            params = workerParameters,
                            dao = dao,
                            client = OkHttpClient(),
                            fileStore = fileStore,
                            notifier = DownloadNotifier(appContext),
                            ioDispatcher = Dispatchers.IO,
                        )
                },
            ).build()
}

private class TrackingDownloadFileStore(
    context: Context,
) : DownloadFileStore(context) {
    val deleteCount = AtomicInteger()

    override fun delete(
        id: String,
        localFileName: String?,
    ): Boolean {
        deleteCount.incrementAndGet()
        return super.delete(id, localFileName)
    }
}

private suspend fun awaitCondition(condition: suspend () -> Boolean) {
    withContext(Dispatchers.IO) {
        withTimeout(5_000L) {
            while (!condition()) delay(10L)
        }
    }
}

private fun entity(
    id: String,
    url: String,
): DownloadTaskEntity =
    DownloadTaskEntity(
        id = id,
        url = url,
        sourcePageUrl = url,
        host = url.substringAfter("://").substringBefore(':').substringBefore('/'),
        title = id,
        mimeType = "video/mp4",
        expectedBytes = null,
        downloadedBytes = 0L,
        quality = "original",
        status = DownloadStatus.QUEUED.name,
        failureReason = null,
        retryCount = 0,
        deletePending = false,
        localFileName = null,
        createdAtMillis = 1L,
        updatedAtMillis = 1L,
    )
