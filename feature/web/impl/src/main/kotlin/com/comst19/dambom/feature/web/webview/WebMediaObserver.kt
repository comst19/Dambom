package com.comst19.dambom.feature.web.webview

import android.webkit.WebView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.comst19.dambom.core.common.net.isUnsupportedVideoService
import com.comst19.dambom.core.domain.model.InlineHls
import com.comst19.dambom.core.domain.model.MediaResourceRequest
import java.util.concurrent.atomic.AtomicLong

internal fun installWebMediaObserver(
    view: WebView,
    tabId: Long,
    generation: AtomicLong,
    onMediaRequest: (Long, Long, MediaResourceRequest) -> Unit,
) {
    if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addWebMessageListener(
                view,
                "dambomMedia",
                setOf("*"),
            ) { webView, message, sourceOrigin, isMainFrame, _ ->
                if (sourceOrigin.scheme !in setOf("http", "https")) return@addWebMessageListener
                if (message.type != WebMessageCompat.TYPE_STRING) return@addWebMessageListener
                val request =
                    parseWebMediaMessage(message.data, webView.url, isMainFrame)
                        ?: return@addWebMessageListener
                if (request.inlineHls != null) {
                    val origin = sourceOrigin.toString().trimEnd('/')
                    if (origin.isUnsupportedVideoService()) return@addWebMessageListener
                    val headers = mapOf("Referer" to "$origin/", "Origin" to origin)
                    onMediaRequest(tabId, generation.get(), request.copy(headers = headers))
                } else {
                    onMediaRequest(tabId, generation.get(), request)
                }
            }
            WebViewCompat.addDocumentStartJavaScript(view, WEB_MEDIA_OBSERVER_SCRIPT, setOf("*"))
        }
    }
}

internal const val WEB_MEDIA_OBSERVER_SCRIPT = """
(() => {
  if (window.__dambomMediaObserver || !window.dambomMedia) return;
  window.__dambomMediaObserver = true;
  const sent = new Map();
  const httpUrl = (value) => {
    try {
      const url = new URL(value, document.baseURI);
      return /^https?:$/.test(url.protocol) && !url.username && !url.password ? url.href : '';
    } catch (_) { return ''; }
  };
  const report = (value, poster = '', title = '') => {
    try {
      const url = httpUrl(value);
      const thumbnail = poster ? httpUrl(poster) : '';
      const label = title.trim().slice(0, 512);
      const metadata = JSON.stringify([thumbnail, label]);
      if (!url || (sent.has(url) && ((!thumbnail && !label) || sent.get(url) === metadata))) return;
      if (!sent.has(url) && sent.size >= 128) return;
      sent.set(url, metadata);
      window.dambomMedia.postMessage(JSON.stringify({url: url, poster: thumbnail, title: label, pageUrl: location.href}));
    } catch (_) {}
  };
  const protectedSources = new Set();
  const reportProtection = (element) => {
    if (!(element instanceof HTMLMediaElement)) return;
    const source = httpUrl(element.currentSrc || element.getAttribute('src') || '') || location.href;
    if (protectedSources.has(source) || protectedSources.size >= 128) return;
    protectedSources.add(source);
    window.dambomMedia.postMessage(JSON.stringify({url: source, pageUrl: location.href, protected: true}));
  };
  document.addEventListener('encrypted', (event) => reportProtection(event.target), true);
  const inspect = (element) => {
    if (element instanceof HTMLMediaElement) {
      const poster = element instanceof HTMLVideoElement ? element.poster : '';
      const title = [element.getAttribute('title'), element.getAttribute('aria-label')].find(value => value && value.trim()) || '';
      if (element.currentSrc) report(element.currentSrc, poster, title);
      if (element.getAttribute('src')) report(element.src, poster, title);
      element.querySelectorAll('source[src]').forEach((source) => report(source.src, poster, title));
    }
    if (element.querySelectorAll) element.querySelectorAll('video,audio').forEach(inspect);
  };
  document.addEventListener('loadedmetadata', (event) => inspect(event.target), true);
  document.addEventListener('play', (event) => inspect(event.target), true);
  document.addEventListener('DOMContentLoaded', () => inspect(document), {once: true});
  new MutationObserver((mutations) => mutations.forEach((mutation) => {
    if (mutation.type === 'attributes') {
      inspect(mutation.target.closest('video,audio') || mutation.target);
    } else {
      mutation.addedNodes.forEach((node) => { if (node.nodeType === 1) inspect(node.closest('video,audio') || node); });
    }
  })).observe(document, {childList: true, subtree: true, attributes: true, attributeFilter: ['src', 'poster', 'title', 'aria-label']});
  const mediaType = (value) => /^(video\/|audio\/(x-)?mpegurl|application\/(vnd\.apple\.mpegurl|x-mpegurl|dash\+xml))/i.test(value || '');
  const blobs = new Set();
  const maxBytes = ${InlineHls.MAX_BYTES};
  const reportPlaylist = async (url, mime, read) => {
    if (!/mpegurl/i.test(mime) || blobs.has(url) || blobs.size >= 4) return;
    blobs.add(url);
    const page = location.href;
    try {
      let body = read();
      if (body instanceof ArrayBuffer && body.byteLength <= maxBytes) body = new TextDecoder().decode(body);
      if (body instanceof Blob && body.size <= maxBytes) body = await body.text();
      if (body instanceof Response) body = await body.text();
      if (typeof body !== 'string' || body.length > maxBytes || page !== location.href) return;
      const text = body.trimStart();
      if (text.startsWith('#EXTM3U')) window.dambomMedia.postMessage('HLS\n' + page + '\n' + text);
    } catch (_) {}
  };
  if (window.fetch) {
    const originalFetch = window.fetch;
    window.fetch = function(input, init) {
      const method = ((init && init.method) || (input && input.method) || 'GET').toUpperCase();
      return originalFetch.apply(this, arguments).then((response) => {
        const mime = response.headers.get('Content-Type');
        if (method === 'GET' && mediaType(mime)) {
          if (!response.url.startsWith('blob:')) report(response.url);
          else if (response.ok && Number(response.headers.get('Content-Length') || Infinity) <= maxBytes) {
            reportPlaylist(response.url, mime, () => response.clone());
          }
        }
        return response;
      });
    };
  }
  const originalOpen = XMLHttpRequest.prototype.open;
  const xhrMethods = new WeakMap();
  XMLHttpRequest.prototype.open = function(method) {
    if (!xhrMethods.has(this)) {
      this.addEventListener('load', () => {
        const mime = this.getResponseHeader('Content-Type');
        if (xhrMethods.get(this) !== 'GET' || !mediaType(mime)) return;
        if (!this.responseURL.startsWith('blob:')) report(this.responseURL);
        else if (this.status === 200) reportPlaylist(this.responseURL, mime, () => this.response);
      });
    }
    xhrMethods.set(this, String(method).toUpperCase());
    return originalOpen.apply(this, arguments);
  };
})();
"""
