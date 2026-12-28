package com.comst19.dambom.core.common.url

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HttpUrlTextTest {
    @Test
    fun `malformed shared URL is ignored`() {
        assertNull(extractHttpUrl("https://bad_host/video"))
    }

    @Test
    fun `malformed first URL does not hide later valid URL`() {
        assertEquals(
            "https://example.com/video.mp4",
            extractHttpUrl("https://bad_host/video https://example.com/video.mp4"),
        )
    }

    @Test
    fun `shared text extracts the first http url`() {
        assertEquals("https://example.com/video.mp4", extractHttpUrl("영상 링크 https://example.com/video.mp4 확인"))
    }

    @Test
    fun `non url text is ignored`() {
        assertNull(extractHttpUrl("링크가 없는 텍스트"))
    }
}
