package com.comst19.dambom.core.data.subtitle

import com.comst19.dambom.core.common.net.GEMMA_MODEL_FILENAME
import com.comst19.dambom.core.common.net.GemmaModelDescriptor
import com.comst19.dambom.core.common.net.GemmaModelTransfer
import com.comst19.dambom.core.common.net.ModelTransferException
import com.comst19.dambom.core.coroutine.IoDispatcher
import com.comst19.dambom.core.network.di.GemmaModelHttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

@Singleton
internal class OkHttpGemmaModelTransfer
    @Inject
    constructor(
        @GemmaModelHttpClient private val client: OkHttpClient,
        @IoDispatcher private val io: CoroutineDispatcher,
    ) : GemmaModelTransfer {
        override suspend fun fetchCatalog(): GemmaModelDescriptor = fetchGemmaCatalog(client, io = io)

        override suspend fun downloadVerified(
            descriptor: GemmaModelDescriptor,
            destination: File,
            onBytes: (Long) -> Unit,
        ) {
            downloadVerifiedModel(client, descriptor, destination, io, onBytes)
        }
    }

internal fun parseGemmaCatalog(content: String): GemmaModelDescriptor {
    val root = Json.parseToJsonElement(content).jsonObject
    val revision = root.getValue("sha").jsonPrimitive.content
    val file =
        root
            .getValue("siblings")
            .jsonArray
            .map { it.jsonObject }
            .single { it["rfilename"]?.jsonPrimitive?.content == GEMMA_MODEL_FILENAME }
    val sha =
        file
            .getValue("lfs")
            .jsonObject
            .getValue("sha256")
            .jsonPrimitive.content
    val size = file.getValue("size").jsonPrimitive.long
    require(revision.matches(Regex("[a-f0-9]{40}")) && sha.matches(Regex("[a-f0-9]{64}")))
    require(size in 1..MAX_MODEL_BYTES)
    return GemmaModelDescriptor(revision, sha, size, "$GEMMA_REPOSITORY/resolve/$revision/$GEMMA_MODEL_FILENAME")
}

internal fun parseGemmaCatalog(body: ResponseBody): GemmaModelDescriptor {
    val source = body.source()
    modelNetworkRead { source.request(MAX_MODEL_CATALOG_BYTES + 1) }
    require(source.buffer.size <= MAX_MODEL_CATALOG_BYTES) { "Model catalog is too large" }
    return parseGemmaCatalog(source.buffer.readUtf8())
}

internal suspend fun fetchGemmaCatalog(
    client: OkHttpClient,
    url: String = GEMMA_CATALOG,
    io: CoroutineDispatcher = Dispatchers.IO,
): GemmaModelDescriptor =
    withResponse(client, Request.Builder().url(url).build(), io) { response ->
        checkModelResponse(response)
        parseGemmaCatalog(response.body)
    }

internal suspend fun downloadVerifiedModel(
    client: OkHttpClient,
    descriptor: GemmaModelDescriptor,
    destination: File,
    io: CoroutineDispatcher = Dispatchers.IO,
    onBytes: (Long) -> Unit,
) {
    val temporary = File(destination.path + ".part")
    try {
        withResponse(client, Request.Builder().url(descriptor.url).build(), io) { response ->
            checkModelResponse(response)
            check(response.code == HttpURLConnection.HTTP_OK)
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            var reported = 0L
            response.body.byteStream().use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(MODEL_COPY_BUFFER)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = modelNetworkRead { input.read(buffer) }
                        if (count < 0) {
                            if (bytes < descriptor.bytes) {
                                throw ModelTransferException(IOException("Incomplete model response"))
                            }
                            break
                        }
                        bytes += count
                        check(bytes <= descriptor.bytes)
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        if (bytes - reported >= MODEL_PROGRESS_BYTES || bytes == descriptor.bytes) {
                            onBytes(bytes)
                            reported = bytes
                        }
                    }
                }
            }
            val sha = digest.digest().joinToString("") { "%02x".format(it) }
            check(bytes == descriptor.bytes && sha == descriptor.sha256) { "Model integrity check failed" }
            currentCoroutineContext().ensureActive()
            check(temporary.renameTo(destination))
        }
    } finally {
        withContext(NonCancellable) { withContext(io) { temporary.delete() } }
    }
}

private suspend fun <T> withResponse(
    client: OkHttpClient,
    request: Request,
    io: CoroutineDispatcher,
    block: suspend (Response) -> T,
): T =
    coroutineScope {
        val call = client.newCall(request)
        val cancellation =
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    call.cancel()
                }
            }
        try {
            withContext(io) { modelNetworkRead { call.execute() }.use { block(it) } }
        } catch (failure: IOException) {
            currentCoroutineContext().ensureActive()
            throw failure
        } finally {
            cancellation.cancel()
        }
    }

private fun checkModelResponse(response: Response) {
    if (response.code in
        setOf(
            HttpURLConnection.HTTP_CLIENT_TIMEOUT,
            HTTP_TOO_MANY_REQUESTS,
            HttpURLConnection.HTTP_INTERNAL_ERROR,
            HttpURLConnection.HTTP_BAD_GATEWAY,
            HttpURLConnection.HTTP_UNAVAILABLE,
            HttpURLConnection.HTTP_GATEWAY_TIMEOUT,
        )
    ) {
        throw ModelTransferException(IOException("Model server returned HTTP ${response.code}"))
    }
    check(response.isSuccessful) { "Model server returned HTTP ${response.code}" }
}

private inline fun <T> modelNetworkRead(read: () -> T): T =
    try {
        read()
    } catch (failure: SSLException) {
        throw failure
    } catch (failure: IOException) {
        throw ModelTransferException(failure)
    }

private const val GEMMA_REPOSITORY = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm"
private const val GEMMA_CATALOG =
    "https://huggingface.co/api/models/litert-community/gemma-4-E2B-it-litert-lm?blobs=true"
private const val MAX_MODEL_BYTES = 6_000_000_000L
private const val MODEL_COPY_BUFFER = 65_536
private const val MODEL_PROGRESS_BYTES = 1_048_576L
private const val MAX_MODEL_CATALOG_BYTES = 2L * 1024 * 1024
private const val HTTP_TOO_MANY_REQUESTS = 429
