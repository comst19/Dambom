package com.comst19.dambom.core.common.net

import java.net.URI

data class XPost(
    val handle: String,
    val statusId: String,
)

fun String.xPost(): XPost? {
    val (handle, statusId) =
        runCatching { URI(this) }
            .getOrNull()
            ?.takeIf { it.host?.lowercase() in X_HOSTS }
            ?.let { X_STATUS_PATH_REGEX.matchEntire(it.path) }
            ?.destructured ?: return null
    return XPost(handle, statusId)
}

private val X_STATUS_PATH_REGEX = Regex("^/([^/]+)/status/(\\d+)(?:/.*)?$")
private val X_HOSTS =
    setOf(
        "x.com",
        "www.x.com",
        "mobile.x.com",
        "twitter.com",
        "www.twitter.com",
        "mobile.twitter.com",
    )
