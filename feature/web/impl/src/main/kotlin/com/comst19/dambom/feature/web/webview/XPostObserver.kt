package com.comst19.dambom.feature.web.webview

import android.webkit.WebView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.comst19.dambom.core.common.net.xPost
import com.comst19.dambom.feature.web.XPostMedia
import com.comst19.dambom.feature.web.detectedVideoKey
import org.json.JSONObject
import java.net.URI

internal fun installXPostObserver(
    view: WebView,
    onMedia: (XPostMedia) -> Unit,
) {
    if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
        !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    ) {
        return
    }
    val origins = setOf("https://x.com", "https://*.x.com", "https://twitter.com", "https://*.twitter.com")
    WebViewCompat.addWebMessageListener(view, "dambomPost", origins) { webView, message, _, mainFrame, _ ->
        if (!mainFrame || message.type != WebMessageCompat.TYPE_STRING) return@addWebMessageListener
        parsePostMedia(message.data, webView.url)?.let(onMedia)
    }
    WebViewCompat.addDocumentStartJavaScript(view, X_POST_OBSERVER, origins)
}

internal fun parsePostMedia(
    message: String?,
    pageUrl: String?,
): XPostMedia? {
    val post = pageUrl?.xPost() ?: return null
    return message
        ?.takeIf { it.length <= MAX_POST_MESSAGE_LENGTH }
        ?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?.takeIf { it.optString("post").xPost()?.statusId == post.statusId }
        ?.let { json ->
            val urls = json.optJSONArray("urls") ?: return@let null
            val keys = (0 until urls.length()).mapNotNullTo(mutableSetOf()) { postMediaKey(urls.optString(it)) }
            XPostMedia(keys, blocked = json.optBoolean("blocked"))
        }
}

private fun postMediaKey(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    return when (uri.host) {
        "video.twimg.com" -> url.detectedVideoKey()
        "pbs.twimg.com" -> POSTER_ID.find(uri.path)?.let { "x:${it.groupValues[1]}" }
        else -> null
    }
}

private val POSTER_ID = Regex("/(?:ext_tw_video|amplify_video)_thumb/(\\d+)/")
private const val MAX_POST_MESSAGE_LENGTH = 16_384

internal const val X_POST_OBSERVER = """
(() => {
  if (window !== top || !window.dambomPost) return;
  let last = '';
  const inspect = () => {
    const urls = [];
    const status = url => new URL(url).pathname.match(/^\/[^/]+\/status\/(\d+)(?:\/|$)/)?.[1];
    const id = status(location.href);
    if (!id) return;
    const blocked = !!document.querySelector('[role="dialog"], input[autocomplete="username"], input[type="password"]');
    if (!blocked) {
      for (const video of document.querySelectorAll('article video')) {
        const article = video.closest('article');
        const link = article.querySelector('time')?.closest('a[href]');
        if (!link || status(link.href) !== id || video.closest('[data-testid="quoteTweet"]')) continue;
        urls.push(video.currentSrc || video.src, video.poster);
        video.querySelectorAll('source[src]').forEach(source => urls.push(source.src));
      }
    }
    const message = JSON.stringify({post: location.href, urls, blocked});
    if (message !== last) window.dambomPost.postMessage(message);
    last = message;
  };
  document.addEventListener('loadedmetadata', inspect, true);
  new MutationObserver(inspect).observe(document, {
    subtree: true, childList: true, attributes: true, attributeFilter: ['src', 'poster', 'href', 'role']
  });
})();
"""
