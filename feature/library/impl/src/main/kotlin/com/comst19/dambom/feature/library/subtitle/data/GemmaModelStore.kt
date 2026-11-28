package com.comst19.dambom.feature.library.subtitle.data

import android.content.Context
import android.os.StatFs
import android.os.SystemClock
import com.comst19.dambom.core.common.net.GEMMA_MODEL_FILENAME
import com.comst19.dambom.core.common.net.GemmaModelTransfer
import com.comst19.dambom.core.coroutine.IoDispatcher
import com.comst19.dambom.feature.library.subtitle.model.ModelDownloadProgress
import com.comst19.dambom.feature.library.subtitle.model.ModelDownloadStage
import com.comst19.dambom.feature.library.subtitle.model.modelDownloadProgress
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
internal class GemmaModelStore
    @Inject
    constructor(
        @ApplicationContext context: Context,
        @IoDispatcher private val io: CoroutineDispatcher,
        private val transfer: GemmaModelTransfer,
    ) {
        private val directory by lazy { File(context.noBackupFilesDir, "translation-models") }
        private val receipt by lazy { File(directory, "gemma.verified") }
        val model by lazy { File(directory, GEMMA_MODEL_FILENAME) }
        val access = Mutex()

        suspend fun installed(): Boolean =
            withContext(io) {
                val recorded = receipt.takeIf(File::isFile)?.readLines().orEmpty()
                model.isFile && recorded.size == 2 && recorded[1].toLongOrNull() == model.length()
            }

        suspend fun download(
            onBytes: (ModelDownloadProgress) -> Unit,
            validate: suspend (File) -> Unit,
        ) = access.withLock {
            val catalog = transfer.fetchCatalog()
            if (installed() && withContext(io) { receipt.readLines().first() == catalog.sha256 }) return@withLock
            withContext(io) {
                check(directory.isDirectory || directory.mkdirs())
                check(StatFs(directory.path).availableBytes > catalog.bytes + MODEL_SPACE_RESERVE)
            }
            val candidate = File(directory, "candidate.litertlm")
            try {
                val started = SystemClock.elapsedRealtime()
                transfer.downloadVerified(catalog, candidate) { bytes ->
                    onBytes(modelDownloadProgress(bytes, catalog.bytes, SystemClock.elapsedRealtime() - started))
                }
                onBytes(ModelDownloadProgress(catalog.bytes, catalog.bytes, stage = ModelDownloadStage.VERIFYING))
                validate(candidate)
                withContext(io) {
                    currentCoroutineContext().ensureActive()
                    check(candidate.renameTo(model))
                    receipt.writeText("${catalog.sha256}\n${catalog.bytes}\n")
                }
            } finally {
                withContext(NonCancellable) { withContext(io) { candidate.delete() } }
            }
        }

        suspend fun delete() =
            access.withLock {
                withContext(io) {
                    check(!model.exists() || model.delete())
                    check(!receipt.exists() || receipt.delete())
                    val partial = File(model.path + ".part")
                    check(!partial.exists() || partial.delete())
                    File(directory, "candidate.litertlm").delete()
                    File(directory, "candidate.litertlm.part").delete()
                    Unit
                }
            }
    }

private const val MODEL_SPACE_RESERVE = 256_000_000L
