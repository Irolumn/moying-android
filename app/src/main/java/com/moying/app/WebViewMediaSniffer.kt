package com.moying.app

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * 安全的无界面 Android WebView 媒体嗅探器（模式借鉴自 GitHub 开源项目 m-salehi-v/mrowser 与 combodevy/CCTVfreeBox）：
 * - 仅在播放页 HTML 无法直接免嗅提取 `.m3u8`/`.mp4` 时按需调用；
 * - 禁用文件访问，拦截图片/字体/样式表加速加载；
 * - 命中真实流媒体请求后连同 `Referer`/`User-Agent`/`Cookie` 一并返回并立即销毁 WebView，防止内存泄漏或 403。
 */
internal object WebViewMediaSniffer {
    private const val SniffTimeoutMillis = 12_000L
    private val BlockedAssetExtensions = setOf(".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico", ".woff", ".woff2", ".ttf", ".otf")
    private val appContextRef = AtomicReference<Context?>(null)

    fun init(context: Context) {
        appContextRef.compareAndSet(null, context.applicationContext)
    }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(
        pageUrl: String,
        headers: Map<String, String>,
        sniffKeywords: List<String>,
        excludeKeywords: List<String> = emptyList(),
        timeoutMillis: Long = SniffTimeoutMillis,
    ): XbpqDirectMedia? {
        val context = appContextRef.get() ?: return null
        val result = CompletableDeferred<XbpqDirectMedia?>()
        val mainHandler = Handler(Looper.getMainLooper())
        var webView: WebView? = null

        return try {
            withContext(Dispatchers.Main.immediate) {
                val view = WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.loadsImagesAutomatically = false
                    settings.blockNetworkImage = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.cacheMode = WebSettings.LOAD_NO_CACHE
                    settings.userAgentString = headers["User-Agent"]
                        ?: headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
                        ?: XbpqRuleEngine.DefaultBrowserUserAgent

                    webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): WebResourceResponse? {
                            val reqUrl = request?.url?.toString()?.trim().orEmpty()
                            if (reqUrl.isEmpty()) return super.shouldInterceptRequest(view, request)

                            if (!result.isCompleted && XbpqRuleEngine.isCandidatePlayableMedia(reqUrl, sniffKeywords, excludeKeywords)) {
                                val captured = buildMap {
                                    headers.forEach { (k, v) -> put(k, v) }
                                    request?.requestHeaders?.forEach { (k, v) ->
                                        if (k.equals("Referer", true) || k.equals("Origin", true) || k.equals("User-Agent", true)) {
                                            put(k, v)
                                        }
                                    }
                                    putIfAbsent("Referer", pageUrl)
                                    val cookie = runCatching { CookieManager.getInstance().getCookie(reqUrl) }.getOrNull()
                                    if (!cookie.isNullOrBlank()) put("Cookie", cookie)
                                }
                                result.complete(XbpqDirectMedia(reqUrl, MediaRequestHeaders.normalize(captured)))
                                return emptyWebResponse()
                            }

                            val lowerPath = reqUrl.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
                            if (BlockedAssetExtensions.any { lowerPath.endsWith(it) }) {
                                return emptyWebResponse()
                            }
                            return super.shouldInterceptRequest(view, request)
                        }
                    }
                }
                webView = view
                val extraHeaders = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
                if (extraHeaders.isEmpty()) view.loadUrl(pageUrl) else view.loadUrl(pageUrl, extraHeaders)
            }
            withTimeoutOrNull(timeoutMillis) { result.await() }
        } catch (_: Throwable) {
            null
        } finally {
            val viewToDestroy = webView
            if (viewToDestroy != null) {
                mainHandler.post {
                    runCatching {
                        viewToDestroy.stopLoading()
                        viewToDestroy.webViewClient = WebViewClient()
                        viewToDestroy.loadUrl("about:blank")
                        viewToDestroy.clearHistory()
                        viewToDestroy.destroy()
                    }
                }
            }
        }
    }

    private fun emptyWebResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
}
