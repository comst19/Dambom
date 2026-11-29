package com.comst19.dambom.core.data.download

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadHttpResumeTest {
    @Test
    fun `buildDownloadRequest omits range headers when starting fresh`() {
        val request = buildDownloadRequest("https://cdn.example/video.mp4", rangeStart = 0L, validator = "\"v1\"")

        assertNull(request.header("Range"))
        assertNull(request.header("If-Range"))
    }

    @Test
    fun `buildDownloadRequest sends range and if range for strong validator`() {
        val request = buildDownloadRequest("https://cdn.example/video.mp4", rangeStart = 128L, validator = "\"v1\"")

        assertEquals("bytes=128-", request.header("Range"))
        assertEquals("\"v1\"", request.header("If-Range"))
    }

    @Test
    fun `prepareDownloadRequest restarts when partial exists without strong validator`() {
        assertEquals(
            DownloadResumeDecision.RestartWithoutPartial,
            prepareDownloadRequest("https://cdn.example/video.mp4", partialBytes = 128L, rawValidator = null),
        )
        assertEquals(
            DownloadResumeDecision.RestartWithoutPartial,
            prepareDownloadRequest("https://cdn.example/video.mp4", partialBytes = 128L, rawValidator = "W/\"v1\""),
        )

        val ready =
            prepareDownloadRequest("https://cdn.example/video.mp4", partialBytes = 128L, rawValidator = "\"v1\"")
                as DownloadResumeDecision.RequestReady
        assertEquals(128L, ready.rangeStart)
        assertEquals("bytes=128-", ready.request.header("Range"))
        assertEquals("\"v1\"", ready.request.header("If-Range"))
    }

    @Test
    fun `buildDownloadRequest rejects missing or weak validator when resuming`() {
        assertTrue(runCatching { buildDownloadRequest("https://cdn.example/video.mp4", 128L, null) }.isFailure)
        assertTrue(runCatching { buildDownloadRequest("https://cdn.example/video.mp4", 128L, "   ") }.isFailure)
        assertTrue(runCatching { buildDownloadRequest("https://cdn.example/video.mp4", 128L, "W/\"v1\"") }.isFailure)
    }

    @Test
    fun `downloadValidator prefers strong etag falls back to last modified and rejects weak etag`() {
        val strongEtag =
            response(
                code = 200,
                headers = mapOf("ETag" to "\"v1\"", "Last-Modified" to "Wed, 21 Oct 2015 07:28:00 GMT"),
            )
        val lastModifiedOnly =
            response(
                code = 200,
                headers = mapOf("Last-Modified" to "Wed, 21 Oct 2015 07:28:00 GMT"),
            )
        val weakEtagWithLastModified =
            response(
                code = 200,
                headers = mapOf("ETag" to "W/\"v1\"", "Last-Modified" to "Wed, 21 Oct 2015 07:28:00 GMT"),
            )
        val blankEtag =
            response(
                code = 206,
                headers = mapOf("ETag" to "", "Last-Modified" to "Wed, 21 Oct 2015 07:28:00 GMT"),
            )
        val missingValidators = response(code = 206)

        assertEquals("\"v1\"", strongEtag.downloadValidator())
        assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", lastModifiedOnly.downloadValidator())
        assertNull(weakEtagWithLastModified.downloadValidator())
        assertEquals("", blankEtag.downloadValidator())
        assertNull(missingValidators.downloadValidator())
    }

    @Test
    fun `matching 206 resolves to append with total bytes from content range`() {
        val response =
            response(
                code = 206,
                body = "def",
                headers = mapOf("Content-Range" to "bytes 3-5/6", "ETag" to "\"v1\""),
            )

        val disposition = response.resolveDownloadDisposition(rangeStart = 3L)

        assertEquals(
            DownloadResponseDisposition.Write(
                append = true,
                initialBytes = 3L,
                totalBytes = 6L,
                validator = "\"v1\"",
            ),
            disposition,
        )
    }

    @Test
    fun `wildcard content range total falls back to content length plus initial bytes`() {
        val response =
            response(
                code = 206,
                body = "defg",
                headers = mapOf("Content-Range" to "bytes 3-6/*"),
            )

        val disposition = response.resolveDownloadDisposition(rangeStart = 3L)

        assertEquals(
            DownloadResponseDisposition.Write(
                append = true,
                initialBytes = 3L,
                totalBytes = 7L,
                validator = null,
            ),
            disposition,
        )
    }

    @Test
    fun `200 response to ranged request overwrites from zero`() {
        val response =
            response(
                code = 200,
                body = "replacement",
                headers = mapOf("ETag" to "\"v2\""),
            )

        val disposition = response.resolveDownloadDisposition(rangeStart = 3L)

        assertEquals(
            DownloadResponseDisposition.Write(
                append = false,
                initialBytes = 0L,
                totalBytes = 11L,
                validator = "\"v2\"",
            ),
            disposition,
        )
    }

    @Test
    fun `416 and mismatched 206 start offset restart only when resuming`() {
        val unsatisfiable = response(code = 416)
        val mismatchedPartial =
            response(
                code = 206,
                body = "abc",
                headers = mapOf("Content-Range" to "bytes 0-2/6"),
            )
        val missingRangePartial = response(code = 206, body = "abc")

        assertEquals(DownloadResponseDisposition.Restart, unsatisfiable.resolveDownloadDisposition(rangeStart = 3L))
        assertEquals(DownloadResponseDisposition.Restart, mismatchedPartial.resolveDownloadDisposition(rangeStart = 3L))
        assertEquals(
            DownloadResponseDisposition.Restart,
            missingRangePartial.resolveDownloadDisposition(rangeStart = 3L),
        )
        assertFalse(unsatisfiable.requiresRestart(rangeStart = 0L))
        assertTrue(unsatisfiable.resolveDownloadDisposition(rangeStart = 0L) is DownloadResponseDisposition.Write)
    }

    private fun response(
        code: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
    ): Response =
        Response
            .Builder()
            .request(Request.Builder().url("https://cdn.example/video.mp4").build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("test")
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .body(body.toResponseBody("video/mp4".toMediaType()))
            .build()
}
