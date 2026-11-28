package com.comst19.dambom.feature.library.subtitle

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.comst19.dambom.core.common.net.GemmaModelDescriptor
import com.comst19.dambom.core.common.net.GemmaModelTransfer
import com.comst19.dambom.core.testing.MainDispatcherRule
import com.comst19.dambom.feature.library.subtitle.data.GemmaModelStore
import com.comst19.dambom.feature.library.subtitle.model.ModelDownloadProgress
import com.comst19.dambom.feature.library.subtitle.model.ModelDownloadStage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(ExperimentalCoroutinesApi::class)
class GemmaModelStoreTest {
    @get:Rule val main = MainDispatcherRule()
    private lateinit var rootDir: File
    private lateinit var context: Context

    @Before fun setup() {
        rootDir = Files.createTempDirectory("gemma-store-test").toFile()
        ShadowStatFs.registerStats(File(rootDir, "translation-models"), 1_000_000, 1_000_000, 1_000_000)
        context =
            object : ContextWrapper(ApplicationProvider.getApplicationContext()) {
                override fun getNoBackupFilesDir(): File = rootDir
            }
    }

    @After fun cleanup() {
        ShadowStatFs.reset()
        rootDir.deleteRecursively()
    }

    @Test fun `download validates candidate writes receipt and publishes model`() =
        runTest(main.dispatcher) {
            val payload = "verified weights"
            val transfer = FakeGemmaModelTransfer(descriptor(payload), payload)
            val store = GemmaModelStore(context, main.dispatcher, transfer)
            val stages = mutableListOf<ModelDownloadStage>()
            var validatedContent: String? = null

            store.download(onBytes = { progress: ModelDownloadProgress -> stages += progress.stage }) { candidate ->
                validatedContent = candidate.readText()
            }

            assertTrue(store.installed())
            assertEquals(payload, validatedContent)
            assertEquals(payload, store.model.readText())
            assertEquals(ModelDownloadStage.VERIFYING, stages.last())
            assertFalse(File(store.model.parentFile, "candidate.litertlm").exists())
        }

    @Test fun `download skips transfer when installed receipt matches catalog sha`() =
        runTest(main.dispatcher) {
            val payload = "verified weights"
            val descriptor = descriptor(payload)
            val transfer = FakeGemmaModelTransfer(descriptor, payload)
            val store = GemmaModelStore(context, main.dispatcher, transfer)

            store.download(onBytes = {}, validate = {})
            assertEquals(1, transfer.downloadCalls)

            store.download(onBytes = {}, validate = { error("Should not re-validate installed model") })
            assertEquals(1, transfer.downloadCalls)
        }

    @Test fun `validation failure removes candidate and preserves previous model`() =
        runTest(main.dispatcher) {
            val previous = "previous weights"
            val next = "next weights"
            val initialStore =
                GemmaModelStore(context, main.dispatcher, FakeGemmaModelTransfer(descriptor(previous), previous))
            initialStore.download(onBytes = {}, validate = {})

            val updatedStore =
                GemmaModelStore(
                    context,
                    main.dispatcher,
                    FakeGemmaModelTransfer(descriptor(next, sha = "c".repeat(64)), next),
                )
            val result =
                runCatching {
                    updatedStore.download(onBytes = {}) { error("Incompatible model") }
                }

            assertTrue(result.isFailure)
            assertEquals(previous, updatedStore.model.readText())
            assertFalse(File(updatedStore.model.parentFile, "candidate.litertlm").exists())
        }

    @Test fun `delete removes model receipt partial and candidate files`() =
        runTest(main.dispatcher) {
            val payload = "verified weights"
            val store = GemmaModelStore(context, main.dispatcher, FakeGemmaModelTransfer(descriptor(payload), payload))
            store.download(onBytes = {}, validate = {})
            val modelDir = checkNotNull(store.model.parentFile)
            val partial = File(store.model.path + ".part").apply { writeText("partial") }
            val candidate = File(modelDir, "candidate.litertlm").apply { writeText("candidate") }
            val candidatePart = File(modelDir, "candidate.litertlm.part").apply { writeText("candidate-part") }

            store.delete()

            assertFalse(store.installed())
            assertFalse(store.model.exists())
            assertFalse(File(modelDir, "gemma.verified").exists())
            assertFalse(partial.exists())
            assertFalse(candidate.exists())
            assertFalse(candidatePart.exists())
        }

    private fun descriptor(
        payload: String,
        sha: String = "b".repeat(64),
    ) = GemmaModelDescriptor(
        revision = "a".repeat(40),
        sha256 = sha,
        bytes = payload.toByteArray().size.toLong(),
        url = "https://example.test/gemma.litertlm",
    )

    private class FakeGemmaModelTransfer(
        private val catalog: GemmaModelDescriptor,
        private val payload: String,
    ) : GemmaModelTransfer {
        var downloadCalls = 0

        override suspend fun fetchCatalog(): GemmaModelDescriptor = catalog

        override suspend fun downloadVerified(
            descriptor: GemmaModelDescriptor,
            destination: File,
            onBytes: (Long) -> Unit,
        ) {
            downloadCalls++
            destination.writeText(payload)
            onBytes(descriptor.bytes)
        }
    }
}
