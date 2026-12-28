package com.comst19.dambom.core.common.url

import com.comst19.dambom.core.common.net.isHttpUrl

fun extractHttpUrl(text: String): String? =
    HTTP_URL_REGEX
        .findAll(text)
        .map { it.value.trimEnd('.', ',', ')', ']', '}') }
        .firstOrNull(String::isHttpUrl)

private val HTTP_URL_REGEX = Regex("https?://[^\\s<]+", RegexOption.IGNORE_CASE)
