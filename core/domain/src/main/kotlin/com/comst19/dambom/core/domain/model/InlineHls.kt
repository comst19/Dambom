package com.comst19.dambom.core.domain.model

import java.security.MessageDigest

class InlineHls private constructor(
    val text: String,
    val url: String,
) {
    companion object {
        const val MAX_BYTES = 512 * 1024
        const val BASE_URL = "https://inline-hls.invalid/"

        fun parse(text: String): InlineHls? {
            if (text.length > MAX_BYTES || !text.startsWith("#EXTM3U")) return null
            val bytes = text.toByteArray()
            return if (bytes.size <= MAX_BYTES) {
                val id = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
                InlineHls(text, "$BASE_URL$id.m3u8")
            } else {
                null
            }
        }
    }
}
