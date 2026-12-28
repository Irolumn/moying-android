package com.moying.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private fun recordablePage(url: String): Boolean = filmPage(url, "", 0) != null

private fun webTarget(raw: String): String? {
    val target = when (val decision = sanitizeBrowserNavigationUrl(raw)) {
        BrowserNavDecision.Block -> return null
        BrowserNavDecision.Allow -> raw
        is BrowserNavDecision.RedirectTo -> decision.url
    }
    return target.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.toString()
}

internal interface FilmWebHostBridge {
    val scrollY: Int
    fun canGoBack(): Boolean
    fun canGoForward(): Boolean
    fun goBack()
    fun goForward()
    fun loadUrl(url: String)
    fun reload()
    fun stopLoading()
    fun onResume()
    fun onPause()
    fun removePendingScrollSave(action: Runnable)
    fun postScrollSave(action: Runnable, delayMillis: Long)
    fun destroy(clearHistory: Boolean, flushCookies: Boolean)
}

private class RealWebViewBridge(val view: WebView) : FilmWebHostBridge {
    override val scrollY: Int get() = view.scrollY
    override fun canGoBack(): Boolean = view.canGoBack()
    override fun canGoForward(): Boolean = view.canGoForward()
    override fun goBack() = view.goBack()
    override fun goForward() = view.goForward()
    override fun loadUrl(url: String) = view.loadUrl(url)
    override fun reload() = view.reload()
    override fun stopLoading() = view.stopLoading()
    override fun onResume() = view.onResume()
    override fun onPause() = view.onPause()
    override fun removePendingScrollSave(action: Runnable) {
        view.removeCallbacks(action)
    }

    override fun postScrollSave(action: Runnable, delayMillis: Long) {
        view.removeCallbacks(action)
        view.postDelayed(action, delayMillis)
    }

    override fun destroy(clearHistory: Boolean, flushCookies: Boolean) {
        view.setOnScrollChangeListener(null)
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        if (clearHistory) runCatching { view.clearHistory() }
        view.webChromeClient = null
        view.webViewClient = WebViewClient()
        view.destroy()
        if (flushCookies) runCatching { CookieManager.getInstance().flush() }
    }
}

/** One session per playing film. The WebView belongs to the session, not to a portrait / split container. */
internal class FilmWebSession {
    private var web: WebView? = null
    private var bridge: FilmWebHostBridge? = null
    private var resumed = false
    private var pending by mutableStateOf(false)
    private var restoreY = 0
    private var visit: ((String, String, Int) -> Unit)? = null
    private var lastVisit: Triple<String, String, Int>? = null
    private var committed = false
    private val savePosition = Runnable { saveVisit() }

    var address by mutableStateOf("")
        private set
    var title by mutableStateOf("")
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var progress by mutableIntStateOf(100)
        private set
    var hasBack by mutableStateOf(false)
        private set
    var hasForward by mutableStateOf(false)
        private set

    internal fun attachBridge(customBridge: FilmWebHostBridge) {
        bridge = customBridge
        dispatchPendingLoad()
    }

    internal fun dispatchPendingLoad() {
        val activeBridge = bridge ?: return
        if (pending && address.isNotBlank()) {
            pending = false
            activeBridge.loadUrl(address)
        }
    }

    internal fun onCommittedNavigation(url: String, pageTitle: String) {
        val activeBridge = bridge ?: return
        progress = 100
        history(activeBridge)
        if (error != null || url.isBlank() || webTarget(url) == null) return
        address = url
        title = formatBrowserDisplayLabel(pageTitle, url, "")
        committed = true
        saveVisit()
    }

    internal fun onScrollChanged() {
        val activeBridge = bridge ?: return
        activeBridge.removePendingScrollSave(savePosition)
        if (committed) activeBridge.postScrollSave(savePosition, 650L)
    }

    fun open(url: String, scrollY: Int = 0) {
        saveVisit()
        val safe = webTarget(url)
        bridge?.stopLoading()
        committed = false
        title = ""
        address = safe.orEmpty()
        restoreY = scrollY.coerceAtLeast(0)
        error = if (safe == null) "仅支持有效的 HTTP 或 HTTPS 网址" else null
        progress = if (safe == null) 100 else 0
        pending = safe != null
    }

    fun back(): Boolean {
        val activeBridge = bridge?.takeIf { it.canGoBack() } ?: return false
        saveVisit()
        restoreY = 0
        activeBridge.goBack()
        return true
    }

    fun forward() {
        val activeBridge = bridge?.takeIf { it.canGoForward() } ?: return
        saveVisit()
        restoreY = 0
        activeBridge.goForward()
    }

    fun refresh() {
        val activeBridge = bridge
        when {
            address.isBlank() -> return
            activeBridge == null -> open(address)
            progress < 100 -> {
                activeBridge.stopLoading()
                progress = 100
                if (!committed) error = "已停止加载"
            }
            else -> {
                saveVisit()
                error = null
                activeBridge.reload()
            }
        }
    }

    private fun saveVisit() {
        val activeBridge = bridge ?: return
        activeBridge.removePendingScrollSave(savePosition)
        val write = visit ?: return
        if (!committed || error != null || pending || !recordablePage(address)) return
        val next = Triple(address, title, maxOf(restoreY, activeBridge.scrollY))
        if (next == lastVisit) return
        lastVisit = next
        write(next.first, next.second, next.third)
    }

    fun setActive(active: Boolean, onVisit: ((String, String, Int) -> Unit)?) {
        if (!active) saveVisit()
        visit = onVisit
        resumed = active
        if (active) {
            bridge?.onResume()
            saveVisit()
        } else bridge?.onPause()
    }

    private fun history(activeBridge: FilmWebHostBridge) {
        hasBack = activeBridge.canGoBack()
        hasForward = activeBridge.canGoForward()
    }

    private fun fail(message: String) {
        error = message
        progress = 100
        committed = false
    }

    private val client by lazy {
        object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                val target = webTarget(url) ?: return true
                if (sanitizeBrowserNavigationUrl(url) is BrowserNavDecision.RedirectTo) {
                    if (request.isForMainFrame) open(target)
                    return true
                }
                if (request.isForMainFrame) {
                    saveVisit()
                    restoreY = 0
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (view !== web || pending) return
                address = url.orEmpty()
                committed = false
                error = null
                title = ""
                progress = 0
                bridge?.let(::history)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (web === view && !pending) {
                    bridge?.let(::history)
                    if (url != null && webTarget(url) != null) address = url
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                if (view !== web || pending || url != view.url) return
                val activeBridge = bridge ?: return
                progress = 100
                history(activeBridge)
                if (error != null || url.isNullOrBlank() || webTarget(url) == null) return
                address = url
                title = formatBrowserDisplayLabel(view.title.orEmpty(), url, "")
                committed = true
                if (restoreY > 0) {
                    val offset = restoreY
                    view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            if (web !== view || address != url || !committed || restoreY != offset) return
                            view.scrollTo(0, offset)
                            restoreY = 0
                        }
                    })
                }
                saveVisit()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, failure: WebResourceError) {
                if (view === web && request.isForMainFrame && !pending && request.url.toString() == address) {
                    fail("页面暂时打不开，请检查网络后重试")
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (view === web && request.isForMainFrame && !pending && request.url.toString() == address) {
                    fail("网站暂时无法提供页面（HTTP " + response.statusCode + "）")
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (web === view) {
                    web = null
                    bridge = null
                    (view.parent as? ViewGroup)?.removeView(view)
                    view.destroy()
                    hasBack = false
                    hasForward = false
                    fail("网页已中断，可以重新加载")
                }
                return true
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(host: FrameLayout): WebView = NestedPagerWebView(host.context).apply {
        CookieManager.getInstance().setAcceptCookie(true)
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            userAgentString = userAgentString.replace("; wv", "")
        }
        webViewClient = this@FilmWebSession.client
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (view === web && error == null && !pending) {
                    this@FilmWebSession.progress = newProgress.coerceIn(0, 100)
                }
            }
            override fun onReceivedTitle(view: WebView, newTitle: String?) {
                if (view === web && !pending && !newTitle.isNullOrBlank()) this@FilmWebSession.title = newTitle
            }
        }
        setOnScrollChangeListener { _, _, _, _, _ -> onScrollChanged() }
    }

    fun bind(host: FrameLayout, dark: Boolean) {
        if (web == null && !pending) return
        val view = web ?: create(host).also {
            web = it
            bridge = RealWebViewBridge(it)
        }
        if (view.parent !== host) {
            (view.parent as? ViewGroup)?.removeView(view)
            host.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (resumed) view.onResume() else view.onPause()
        }
        if (Build.VERSION.SDK_INT >= 33) view.settings.isAlgorithmicDarkeningAllowed = dark
        view.visibility = if (error == null) View.VISIBLE else View.INVISIBLE
        if (pending) {
            pending = false
            view.loadUrl(address)
        }
    }

    fun unbind(host: FrameLayout) {
        val view = web ?: return
        if (view.parent !== host) return
        saveVisit()
        host.removeView(view)
        view.onPause()
    }

    /** 清空本片浏览历史时彻底重置本片 WebView 前后栈、待执行滚动回写与当前页状态，但不清理站点 Cookie/登录态。 */
    fun clearHistory() {
        val activeBridge = bridge
        activeBridge?.removePendingScrollSave(savePosition)
        visit = null
        pending = false
        restoreY = 0
        committed = false
        lastVisit = null
        address = ""
        title = ""
        error = null
        progress = 100
        hasBack = false
        hasForward = false
        web = null
        bridge = null
        activeBridge?.destroy(clearHistory = true, flushCookies = false)
    }

    fun release() {
        saveVisit()
        visit = null
        val activeBridge = bridge ?: return
        activeBridge.removePendingScrollSave(savePosition)
        web = null
        bridge = null
        activeBridge.destroy(clearHistory = false, flushCookies = true)
    }
}

@Composable
internal fun FilmWebPane(
    session: FilmWebSession,
    active: Boolean,
    onClose: () -> Unit,
    onSearch: () -> Unit,
    onBookmark: (String, String) -> Unit,
    bookmarked: (String) -> Boolean,
    onVisit: (String, String, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val dark = Theme.isDark
    val latestVisit by rememberUpdatedState(onVisit)
    DisposableEffect(session, active, hostView) {
        val lifecycle = hostView.findViewTreeLifecycleOwner()?.lifecycle
        fun sync() {
            session.setActive(active && lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) != false) {
                url, label, y -> latestVisit(url, label, y)
            }
        }
        val observer = LifecycleEventObserver { _, _ -> sync() }
        lifecycle?.addObserver(observer)
        sync()
        onDispose {
            lifecycle?.removeObserver(observer)
            session.setActive(false, null)
        }
    }

    val address = session.address
    val domain = remember(address) { address.toHttpUrlOrNull()?.host.orEmpty() }
    val maySave = remember(address) { recordablePage(address) }
    val marked = maySave && bookmarked(address)
    val failed = session.error
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 3.dp).heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            BrowserBarIconButton(
                Theme.IconPaths.Back,
                if (session.hasBack) "网页后退" else "返回本片资料",
                { if (!session.back()) onClose() },
            )
            if (session.hasForward) BrowserBarIconButton(Theme.IconPaths.Chevron, "网页前进", session::forward)
            Row(
                Modifier.weight(1f).heightIn(min = 36.dp).clip(RoundedCornerShape(22.dp))
                    .background(Theme.Colors.Surface.copy(alpha = .66f))
                    .hapticClickable(onClick = onSearch)
                    .semantics { role = Role.Button; contentDescription = "搜索或输入网址，当前网站 $domain" }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AppIcon(Theme.IconPaths.Search, Modifier.size(15.dp), tint = Theme.Colors.Secondary)
                AppText(domain.ifBlank { "搜索或输入网址" }, style = Theme.Type.Caption, maxLines = 1)
            }
            if (maySave) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(21.dp))
                        .hapticClickable { onBookmark(address, session.title.ifBlank { domain }) }
                        .semantics {
                            role = Role.Button
                            contentDescription = if (marked) "取消网页收藏" else "收藏当前网页"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(Theme.IconPaths.Bookmark, Modifier.size(17.dp),
                        tint = if (marked) Theme.Colors.Accent else Theme.Colors.Text, filled = marked)
                }
            }
            val loading = session.progress < 100
            BrowserBarIconButton(
                if (loading) Theme.IconPaths.Close else Theme.IconPaths.Refresh,
                if (loading) "停止加载" else "刷新网页",
                session::refresh,
                enabled = domain.isNotEmpty(),
            )
        }
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (session.progress in 1..99) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(session.progress / 100f).background(Theme.Colors.Accent))
            }
        }

        Box(
            Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(Theme.Colors.Surface),
            contentAlignment = Alignment.Center,
        ) {
            key(session) {
                AndroidView(
                    factory = { FrameLayout(it) },
                    modifier = Modifier.fillMaxSize(),
                    onReset = null,
                    onRelease = session::unbind,
                    update = { session.bind(it, dark) },
                )
            }
            if (failed != null) {
                Column(
                    Modifier.fillMaxSize().background(Theme.Colors.Surface)
                        .verticalScroll(rememberScrollState()).padding(Theme.Space.Large),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                ) {
                    AppText(failed, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                    if (domain.isNotEmpty()) {
                        ActionButton("重新加载", session::refresh, Modifier.fillMaxWidth())
                        ActionButton("用外部浏览器打开", {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)
                            runCatching { context.startActivity(intent) }.onFailure {
                                Toast.makeText(context, "找不到可用的浏览器", Toast.LENGTH_SHORT).show()
                            }
                        }, Modifier.fillMaxWidth(), primary = false)
                    } else {
                        ActionButton("重新搜索", onSearch, Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}
