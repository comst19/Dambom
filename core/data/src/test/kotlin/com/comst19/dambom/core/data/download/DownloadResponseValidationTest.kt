package com.comst19.dambom.core.data.download

import com.comst19.dambom.core.domain.model.DownloadFailureReason
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.IOException

class DownloadResponseValidationTest {
    @Test
    fun `unauthorized and forbidden responses map to access restricted`() {
        assertEquals(
            DownloadFailureReason.ACCESS_RESTRICTED,
            validateDownloadResponse(VIDEO_URL, response(code = 401)) { error("unused") },
        )
        assertEquals(
            DownloadFailureReason.ACCESS_RESTRICTED,
            validateDownloadResponse(VIDEO_URL, response(code = 403)) { error("unused") },
        )
    }

    @Test
    fun `range not satisfiable and other non successful responses map to server`() {
        assertEquals(
            DownloadFailureReason.SERVER,
            validateDownloadResponse(VIDEO_URL, response(code = 416)) { error("unused") },
        )
        assertEquals(
            DownloadFailureReason.SERVER,
            validateDownloadResponse(VIDEO_URL, response(code = 500)) { error("unused") },
        )
    }

    @Test
    fun `text and json content types fail even for video urls without reading partial prefix`() {
        var partialReads = 0
        assertEquals(
            DownloadFailureReason.UNSUPPORTED_FORMAT,
            validateDownloadResponse(VIDEO_URL, response(contentType = "text/html", body = "<html>denied</html>")) {
                partialReads++
                ByteArray(0)
            },
        )
        assertEquals(
            DownloadFailureReason.UNSUPPORTED_FORMAT,
            validateDownloadResponse(VIDEO_URL, response(contentType = "application/json", body = "{}")) {
                partialReads++
                ByteArray(0)
            },
        )
        assertEquals(0, partialReads)
    }

    @Test
    fun `extensionless octet stream passes with mp4 signature and fails without it`() {
        val mp4Bytes = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() + ByteArray(12)
        val nonMp4Bytes = "not-an-mp4-stream".toByteArray()

        assertNull(
            validateDownloadResponse(
                EXTENSIONLESS_URL,
                response(contentType = "application/octet-stream", bytes = mp4Bytes),
            ) { error("full response must peek response body") },
        )
        assertEquals(
            DownloadFailureReason.UNSUPPORTED_FORMAT,
            validateDownloadResponse(
                EXTENSIONLESS_URL,
                response(contentType = "application/octet-stream", bytes = nonMp4Bytes),
            ) { error("full response must peek response body") },
        )
    }

    @Test
    fun `resumed extensionless 206 reads mp4 signature from partial prefix instead of response body`() {
        val mp4Header = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray()
        var partialReads = 0
        val partialResponse =
            response(
                code = 206,
                contentType = "application/octet-stream",
                body = "continuation-bytes",
                headers = mapOf("Content-Range" to "bytes 12-29/30"),
            )

        assertNull(
            validateDownloadResponse(EXTENSIONLESS_URL, partialResponse) {
                partialReads++
                mp4Header
            },
        )
        assertEquals(1, partialReads)
    }

    @Test
    fun `partial prefix reader failure propagates directly to caller`() {
        val storageFailure = IOException("Permission denied")
        val partialResponse =
            response(
                code = 206,
                contentType = "application/octet-stream",
                body = "continuation-bytes",
                headers = mapOf("Content-Range" to "bytes 12-29/30"),
            )

        val thrown =
            runCatching {
                validateDownloadResponse(EXTENSIONLESS_URL, partialResponse) { throw storageFailure }
            }.exceptionOrNull()

        assertSame(storageFailure, thrown)
    }

    @Test
    fun `full response rejects text error documents while allowing binary prefix and 206 partial content`() {
        val html = response(contentType = "application/octet-stream", body = "\uFEFF \n<!DOCTYPE html><html></html>")
        val json = response(contentType = "application/octet-stream", body = "  {\"error\":\"expired\"}")
        val binaryStartingWithBrace =
            response(contentType = "application/octet-stream", body = "{\u0000\u0000\u0018mdat")
        val partialStartingWithHtml =
            response(
                code = 206,
                contentType = "video/mp4",
                body = "<html>not-at-start",
                headers = mapOf("Content-Range" to "bytes 10-27/28"),
            )

        assertEquals(
            DownloadFailureReason.UNSUPPORTED_FORMAT,
            validateDownloadResponse(VIDEO_URL, html) { error("unused") },
        )
        assertEquals(
            DownloadFailureReason.UNSUPPORTED_FORMAT,
            validateDownloadResponse(VIDEO_URL, json) { error("unused") },
        )
        assertNull(validateDownloadResponse(VIDEO_URL, binaryStartingWithBrace) { error("unused") })
        assertNull(validateDownloadResponse(VIDEO_URL, partialStartingWithHtml) { error("unused") })
    }

    private fun response(
        code: Int = 200,
        contentType: String = "video/mp4",
        body: String = "video",
        bytes: ByteArray = body.toByteArray(),
        headers: Map<String, String> = emptyMap(),
    ): Response =
        Response
            .Builder()
            .request(Request.Builder().url(VIDEO_URL).build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .body(bytes.toResponseBody(contentType.toMediaType()))
            .build()
}

private const val VIDEO_URL = "https://cdn.example/video.mp4"
private const val EXTENSIONLESS_URL = "https://cdn.example/stream?token=abc"
