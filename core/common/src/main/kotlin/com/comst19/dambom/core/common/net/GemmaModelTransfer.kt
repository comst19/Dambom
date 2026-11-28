package com.comst19.dambom.core.common.net

import java.io.File
import java.io.IOException

const val GEMMA_MODEL_FILENAME = "gemma-4-E2B-it.litertlm"

data class GemmaModelDescriptor(
    val revision: String,
    val sha256: String,
    val bytes: Long,
    val url: String,
)

interface GemmaModelTransfer {
    suspend fun fetchCatalog(): GemmaModelDescriptor

    suspend fun downloadVerified(
        descriptor: GemmaModelDescriptor,
        destination: File,
        onBytes: (Long) -> Unit,
    )
}

class ModelTransferException(
    cause: IOException,
) : IOException(cause)
