package com.comst19.dambom.core.network.fxtwitter.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class VxTwitterResponse(
    @SerialName("tweetID") val tweetId: String,
    @SerialName("user_name") val name: String,
    @SerialName("user_screen_name") val screenName: String,
    val text: String = "",
    @SerialName("media_extended") val media: List<VxMedia> = emptyList(),
) {
    fun originalTweet(statusId: String): FxTweet? {
        if (tweetId != statusId) return null
        val videos =
            media.filter { it.type == "video" }.map { video ->
                FxVideo(
                    url = video.url,
                    width = video.size?.width,
                    height = video.size?.height,
                    thumbnailUrl = video.thumbnailUrl,
                )
            }
        return FxTweet(text, FxAuthor(name, screenName), FxMedia(videos))
    }
}

@Serializable
internal data class VxMedia(
    val type: String,
    val url: String,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    val size: VxMediaSize? = null,
)

@Serializable
internal data class VxMediaSize(
    val width: Int? = null,
    val height: Int? = null,
)
