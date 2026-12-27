package com.moying.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot

internal enum class BrowserSearchEngine(val label: String) {
    DOUBAN("豆瓣"),
    BING("必应"),
    BAIDU("百度"),
}

internal sealed interface BrowserNavDecision {
    data object Allow : BrowserNavDecision
    data class RedirectTo(val url: String) : BrowserNavDecision
    data object Block : BrowserNavDecision
}

internal data class DoubanSuggestCandidate(
    val id: String,
    val title: String,
    val subTitle: String,
    val year: String,
    val type: String,
)

private val DoubanBracketNoiseRegex = Regex("""[\[【(（]([^\]】)）]{0,24})[\]】)）]""")
private val DoubanQualityNoiseRegex = Regex(
    """(?i)\b(4k|2160p|1080p|720p|480p|hd|bd|tc|ts|cam|hdr|dv|web-dl|webrip|bluray|remux|x264|x265|hevc|aac)\b""",
)
private val DoubanCnTagNoiseRegex = Regex(
    """(蓝光|超清|高清|抢先版|未删减|完整版|无删减|全集|国语中字|粤语中字|国粤双语|国语|粤语|中字|双语|字幕版|配音版|更新至\d+集?)""",
)
private val DoubanWhitespaceRegex = Regex("""\s+""")
private val DoubanNumericIdRegex = Regex("""^\d{5,12}$""")
private val BareDomainRegex = Regex("""^[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+(/[^\s]*)?$""")

/** 清洗 TVBox / AppleCMS 常见画质与语种后缀，提升豆瓣检索命中率。 */
internal fun cleanTitleForDouban(rawTitle: String): String {
    val trimmed = rawTitle.trim()
    if (trimmed.isEmpty()) return ""
    val withoutExtension = trimmed.replace(Regex("""(?i)\.(mp4|mkv|m3u8|mov|avi|flv|ts|webm)$"""), "")
    val stripped = withoutExtension
        .replace(DoubanBracketNoiseRegex, " ")
        .replace(DoubanQualityNoiseRegex, " ")
        .replace(DoubanCnTagNoiseRegex, " ")
        .replace(DoubanWhitespaceRegex, " ")
        .trim()
    return stripped.ifBlank { withoutExtension.ifBlank { trimmed } }
}

internal fun encodeBrowserQuery(text: String): String =
    runCatching { URLEncoder.encode(text.trim(), "UTF-8").replace("+", "%20") }
        .getOrElse { text.trim() }

internal fun buildDoubanSubjectUrl(subjectId: String): String =
    "https://m.douban.com/movie/subject/${subjectId.trim()}/"

internal fun buildDoubanSearchUrl(query: String): String {
    val clean = query.trim()
    return if (clean.isEmpty()) "https://m.douban.com/"
    else "https://m.douban.com/search/?query=${encodeBrowserQuery(clean)}"
}

/** 将搜索栏输入解析为直达网址或对应搜索引擎查询地址。 */
internal fun resolveBrowserInputUrl(rawInput: String, engine: BrowserSearchEngine): String {
    val input = rawInput.trim()
    if (input.isEmpty()) return ""
    val lower = input.lowercase(Locale.ROOT)
    if (lower.startsWith("http://") || lower.startsWith("https://")) return input
    if (!input.contains(' ') && BareDomainRegex.matches(input)) return "https://$input"
    val encoded = encodeBrowserQuery(input)
    return when (engine) {
        BrowserSearchEngine.DOUBAN -> "https://m.douban.com/search/?query=$encoded"
        BrowserSearchEngine.BING -> "https://cn.bing.com/search?q=$encoded"
        BrowserSearchEngine.BAIDU -> "https://m.baidu.com/s?word=$encoded"
    }
}

/**
 * 拦截豆瓣网页拉起外部 App 的 `douban://`、`intent://` 与 `/to_app` 跳转：
 * - 普通 `http/https` 直接放行（完整支持站内浏览与豆瓣账号登录）；
 * - `/to_app?url=...` 若内嵌了合法 `http/https` 目标页则直接重定向到网页版；
 * - 其余非 HTTP(S) 外部协议一律拦截，防止观影中途被跳出应用。
 */
internal fun sanitizeBrowserNavigationUrl(rawUrl: String): BrowserNavDecision {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return BrowserNavDecision.Block
    val lower = trimmed.lowercase(Locale.ROOT)
    if (lower == "about:blank") return BrowserNavDecision.Allow
    if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
        return BrowserNavDecision.Block
    }
    if (lower.contains("douban.com/to_app")) {
        val embedded = extractQueryParam(trimmed, "url")
        if (!embedded.isNullOrBlank()) {
            val decodedLower = embedded.lowercase(Locale.ROOT)
            if ((decodedLower.startsWith("http://") || decodedLower.startsWith("https://")) &&
                !decodedLower.contains("douban.com/to_app")
            ) {
                return BrowserNavDecision.RedirectTo(embedded)
            }
        }
        return BrowserNavDecision.Block
    }
    return BrowserNavDecision.Allow
}

private fun extractQueryParam(url: String, paramName: String): String? {
    val query = url.substringAfter('?', "").substringBefore('#')
    if (query.isEmpty()) return null
    for (pair in query.split('&')) {
        val eq = pair.indexOf('=')
        if (eq <= 0) continue
        if (pair.substring(0, eq).equals(paramName, ignoreCase = true)) {
            val raw = pair.substring(eq + 1)
            return runCatching { java.net.URLDecoder.decode(raw, "UTF-8") }.getOrNull()
        }
    }
    return null
}

internal fun formatBrowserDisplayLabel(title: String, url: String, fallbackMovieTitle: String): String {
    val cleanTitle = title.trim()
    if (cleanTitle.isNotEmpty() && !cleanTitle.equals("about:blank", ignoreCase = true) &&
        !cleanTitle.startsWith("http://", ignoreCase = true) &&
        !cleanTitle.startsWith("https://", ignoreCase = true)
    ) {
        return cleanTitle
    }
    val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?').trim()
    if (host.isNotEmpty()) return host
    return if (fallbackMovieTitle.isNotBlank()) "豆瓣 · $fallbackMovieTitle" else "内置浏览器"
}

/**
 * 嵌套在 HorizontalPager 内的 WebView 手势仲裁：
 * - 纵向滚动时锁定父 Pager，杜绝阅读网页时页面左右晃动；
 * - 仅当手指明显向右滑且 WebView 已处于最左边缘（无法继续向左滚）时，交还给父 Pager 丝滑滑回影片详情。
 */
internal fun shouldLetParentPagerIntercept(
    dx: Float,
    dy: Float,
    touchSlop: Float,
    canScrollLeft: Boolean,
): Boolean = dx > touchSlop && abs(dx) > abs(dy) * 1.15f && !canScrollLeft

/** 纯 Kotlin 解析豆瓣移动端 `rexxar/api/v2/search` 及 `subject_suggest` 返回的候选条目，JVM 单测零依赖。 */
internal fun parseDoubanSuggestCandidates(json: String): List<DoubanSuggestCandidate> {
    val trimmed = json.trim()
    if (trimmed.isEmpty()) return emptyList()
    return when {
        trimmed.startsWith('[') -> parseLegacyDoubanSuggestArray(trimmed)
        trimmed.startsWith('{') -> parseRexxarDoubanSubjects(trimmed)
        else -> emptyList()
    }
}

private fun parseLegacyDoubanSuggestArray(arrayJson: String): List<DoubanSuggestCandidate> {
    val results = ArrayList<DoubanSuggestCandidate>()
    forEachTopLevelJsonObject(arrayJson) { objBody ->
        val fields = parseJsonObjectMembers(objBody)
        val id = fields["id"].orEmpty().trim()
        val title = fields["title"].orEmpty().trim()
        if (DoubanNumericIdRegex.matches(id) && title.isNotEmpty()) {
            results += DoubanSuggestCandidate(
                id = id,
                title = title,
                subTitle = fields["sub_title"].orEmpty().trim(),
                year = fields["year"].orEmpty().trim(),
                type = fields["type"].orEmpty().trim().lowercase(Locale.ROOT),
            )
        }
    }
    return results
}

private fun parseRexxarDoubanSubjects(rootJson: String): List<DoubanSuggestCandidate> {
    val rootEnd = findJsonContainerEnd(rootJson, 0, '{', '}')
    if (rootEnd <= 1) return emptyList()
    val rootMembers = parseJsonObjectMembers(rootJson.substring(1, rootEnd))
    val subjectsRaw = rootMembers["subjects"]?.trim().orEmpty()
    if (!subjectsRaw.startsWith('{')) return emptyList()
    val subjectsEnd = findJsonContainerEnd(subjectsRaw, 0, '{', '}')
    if (subjectsEnd <= 1) return emptyList()
    val subjectsMembers = parseJsonObjectMembers(subjectsRaw.substring(1, subjectsEnd))
    val itemsRaw = subjectsMembers["items"]?.trim().orEmpty()
    if (!itemsRaw.startsWith('[')) return emptyList()

    val results = ArrayList<DoubanSuggestCandidate>()
    forEachTopLevelJsonObject(itemsRaw) { itemBody ->
        val item = parseJsonObjectMembers(itemBody)
        val targetRaw = item["target"]?.trim().orEmpty()
        val target = if (targetRaw.startsWith('{')) {
            val targetEnd = findJsonContainerEnd(targetRaw, 0, '{', '}')
            if (targetEnd > 1) parseJsonObjectMembers(targetRaw.substring(1, targetEnd)) else emptyMap()
        } else {
            emptyMap()
        }
        val id = (target["id"]?.ifBlank { null } ?: item["target_id"]).orEmpty().trim()
        val title = target["title"].orEmpty().trim()
        val subTitle = target["sub_title"].orEmpty().trim()
        val year = target["year"].orEmpty().trim()
        val type = (item["target_type"]?.ifBlank { null } ?: target["type"]).orEmpty().trim().lowercase(Locale.ROOT)
        if (DoubanNumericIdRegex.matches(id) && title.isNotEmpty()) {
            results += DoubanSuggestCandidate(
                id = id,
                title = title,
                subTitle = subTitle,
                year = year,
                type = type,
            )
        }
    }
    return results
}

private inline fun forEachTopLevelJsonObject(arrayJson: String, onObjectBody: (String) -> Unit) {
    val arrayEnd = findJsonContainerEnd(arrayJson, 0, '[', ']')
    if (arrayEnd <= 1) return
    var i = 1
    while (i < arrayEnd) {
        when (arrayJson[i]) {
            '{' -> {
                val objEnd = findJsonContainerEnd(arrayJson, i, '{', '}')
                if (objEnd < 0 || objEnd >= arrayEnd) return
                onObjectBody(arrayJson.substring(i + 1, objEnd))
                i = objEnd + 1
            }
            '"' -> {
                val (_, next) = readJsonString(arrayJson, i) ?: return
                i = next
            }
            '[' -> {
                val nestedEnd = findJsonContainerEnd(arrayJson, i, '[', ']')
                if (nestedEnd < 0) return
                i = nestedEnd + 1
            }
            else -> i++
        }
    }
}

private fun findJsonContainerEnd(s: String, startIndex: Int, openChar: Char, closeChar: Char): Int {
    if (startIndex < 0 || startIndex >= s.length || s[startIndex] != openChar) return -1
    var depth = 0
    var inStr = false
    var esc = false
    for (idx in startIndex until s.length) {
        val c = s[idx]
        if (inStr) {
            if (esc) esc = false
            else if (c == '\\') esc = true
            else if (c == '"') inStr = false
        } else {
            when (c) {
                '"' -> inStr = true
                openChar -> depth++
                closeChar -> {
                    depth--
                    if (depth == 0) return idx
                }
            }
        }
    }
    return -1
}

private fun parseJsonObjectMembers(body: String): Map<String, String> {
    val map = HashMap<String, String>()
    var i = 0
    val n = body.length
    while (i < n) {
        while (i < n && (body[i].isWhitespace() || body[i] == ',')) i++
        if (i >= n || body[i] != '"') break
        val (key, afterKey) = readJsonString(body, i) ?: break
        i = afterKey
        while (i < n && (body[i].isWhitespace() || body[i] == ':')) i++
        if (i >= n) break
        when (body[i]) {
            '"' -> {
                val (value, afterVal) = readJsonString(body, i) ?: break
                map[key] = value
                i = afterVal
            }
            '{' -> {
                val end = findJsonContainerEnd(body, i, '{', '}')
                if (end < 0) break
                map[key] = body.substring(i, end + 1)
                i = end + 1
            }
            '[' -> {
                val end = findJsonContainerEnd(body, i, '[', ']')
                if (end < 0) break
                map[key] = body.substring(i, end + 1)
                i = end + 1
            }
            else -> {
                val start = i
                while (i < n && body[i] != ',' && body[i] != '}') i++
                map[key] = body.substring(start, i).trim()
            }
        }
    }
    return map
}

private fun readJsonString(s: String, startQuote: Int): Pair<String, Int>? {
    if (startQuote >= s.length || s[startQuote] != '"') return null
    val sb = StringBuilder()
    var i = startQuote + 1
    val n = s.length
    while (i < n) {
        val c = s[i++]
        when (c) {
            '"' -> return sb.toString() to i
            '\\' -> {
                if (i >= n) return null
                when (val esc = s[i++]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 <= n) {
                            val code = s.substring(i, i + 4).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 4
                            }
                        }
                    }
                    else -> sb.append(esc)
                }
            }
            else -> sb.append(c)
        }
    }
    return null
}

private fun normalizeMatchText(text: String): String =
    text.lowercase(Locale.ROOT).replace(Regex("""[\s·•:：\-—_.,，。!！?？'"]+"""), "")

internal fun parseDoubanSuggestBestSubjectId(
    json: String,
    targetTitle: String,
    targetYear: String = "",
): String? {
    val candidates = parseDoubanSuggestCandidates(json)
    if (candidates.isEmpty()) return null
    val videoPool = candidates.filter { it.type == "movie" || it.type == "tv" || it.type.isEmpty() }
    if (videoPool.isEmpty()) return null

    val normalizedTarget = normalizeMatchText(cleanTitleForDouban(targetTitle))
    if (normalizedTarget.isEmpty()) return videoPool.first().id
    val yearInt = Regex("""\d{4}""").find(targetYear)?.value?.toIntOrNull()

    return videoPool.withIndex().maxByOrNull { (index, item) ->
        var score = maxOf(0, 10 - index)
        val normTitle = normalizeMatchText(item.title)
        val normSub = normalizeMatchText(item.subTitle)
        when {
            normTitle == normalizedTarget -> score += 100
            normSub == normalizedTarget && normSub.isNotEmpty() -> score += 80
            normTitle.contains(normalizedTarget) || normalizedTarget.contains(normTitle) -> score += 45
            normSub.isNotEmpty() && (normSub.contains(normalizedTarget) || normalizedTarget.contains(normSub)) -> score += 30
        }
        val itemYear = item.year.toIntOrNull()
        if (yearInt != null && itemYear != null) {
            when (abs(itemYear - yearInt)) {
                0 -> score += 40
                1 -> score += 15
            }
        }
        score
    }?.value?.id
}

/** 通过豆瓣移动端公开搜索接口优先解析出该片官方评分条目页，失败时平滑回退到豆瓣手机搜索页。 */
internal object DoubanMovieResolver {
    private val cache = ConcurrentHashMap<String, String>()
    private val client by lazy {
        MoyingNetwork.sharedClient.newBuilder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun peekCached(title: String, year: String): String? {
        val clean = cleanTitleForDouban(title)
        if (clean.isEmpty()) return null
        return cache["$clean|${year.trim()}"]
    }

    suspend fun resolveInitialUrl(title: String, year: String): String {
        val clean = cleanTitleForDouban(title)
        if (clean.isEmpty()) return "https://m.douban.com/"
        val key = "$clean|${year.trim()}"
        cache[key]?.let { return it }

        val resolved = withContext(Dispatchers.IO) {
            runCatching {
                val encoded = encodeBrowserQuery(clean)
                val url = "https://m.douban.com/rexxar/api/v2/search?q=$encoded&type=movie&start=0&count=5"
                val req = Request.Builder()
                    .url(url)
                    .header("Referer", "https://m.douban.com/search/?query=$encoded")
                    .header("Accept", "application/json, text/plain, */*")
                    .header(
                        "User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36",
                    )
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val body = resp.body?.string().orEmpty()
                    val bestId = parseDoubanSuggestBestSubjectId(body, clean, year)
                    bestId?.let(::buildDoubanSubjectUrl)
                }
            }.getOrNull()
        }
        if (resolved != null) {
            cache[key] = resolved
            return resolved
        }
        return buildDoubanSearchUrl(clean)
    }
}

/** 支持在 Compose HorizontalPager 内丝滑纵滑与左边缘右滑返回详情的 WebView。 */
@SuppressLint("ViewConstructor")
private class NestedPagerWebView(context: Context) : WebView(context) {
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var axisDecision = 0 // 0=未定 1=WebView消费 2=交还父Pager

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                axisDecision = 0
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (axisDecision == 0) {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        if (shouldLetParentPagerIntercept(dx, dy, touchSlop, canScrollHorizontally(-1))) {
                            axisDecision = 2
                            parent?.requestDisallowInterceptTouchEvent(false)
                        } else {
                            axisDecision = 1
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                axisDecision = 0
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * 播放页下部双页容器：
 * - 第 0 页：影片详情、演职员与选集区（默认）；
 * - 第 1 页：手指往左滑打开的内置简洁浏览器（默认直达本片豆瓣评分官网，支持站内登录与搜索影片细节）。
 */
@Composable
internal fun PlayerLowerPaneHost(
    movie: Movie,
    active: Boolean,
    hasOpenOverlay: Boolean,
    splitLayout: Boolean,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    detailPage: @Composable (onOpenBrowser: () -> Unit) -> Unit,
) {
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val scope = rememberCoroutineScope()
    val reducedMotion = LocalReducedMotion.current
    var browserActivated by remember(movie.id) { mutableStateOf(false) }

    LaunchedEffect(pagerState.currentPage, pagerState.targetPage, pagerState.currentPageOffsetFraction) {
        if (!browserActivated && (
                pagerState.currentPage == 1 ||
                pagerState.targetPage == 1 ||
                (pagerState.currentPage == 0 && pagerState.currentPageOffsetFraction > 0.08f)
            )
        ) {
            browserActivated = true
        }
    }

    val openBrowser: () -> Unit = {
        browserActivated = true
        scope.launch {
            if (reducedMotion) pagerState.scrollToPage(1) else pagerState.animateScrollToPage(1)
        }
    }
    val returnToDetails: () -> Unit = {
        scope.launch {
            if (reducedMotion) pagerState.scrollToPage(0) else pagerState.animateScrollToPage(0)
        }
    }

    HorizontalPager(
        state = pagerState,
        modifier = modifier,
        beyondViewportPageCount = if (browserActivated) 1 else 0,
        key = { it },
    ) { page ->
        if (page == 0) {
            detailPage(openBrowser)
        } else {
            PlayerDoubanBrowserPane(
                movie = movie,
                activated = browserActivated,
                browserFocused = active && !hasOpenOverlay && pagerState.currentPage == 1,
                splitLayout = splitLayout,
                bottomPadding = bottomPadding,
                onReturnToDetails = returnToDetails,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** 内置简洁浏览器：默认打开本片豆瓣官网，持久保持登录态，支持系统返回键网页后退与顶栏即时搜影片细节。 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun PlayerDoubanBrowserPane(
    movie: Movie,
    activated: Boolean,
    browserFocused: Boolean,
    splitLayout: Boolean,
    bottomPadding: Dp,
    onReturnToDetails: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cleanTitle = remember(movie.title) { cleanTitleForDouban(movie.title) }
    var resolvedHomeUrl by remember(movie.id, movie.title, movie.year) {
        mutableStateOf(DoubanMovieResolver.peekCached(movie.title, movie.year))
    }
    LaunchedEffect(activated, movie.id, movie.title, movie.year) {
        if (!activated || resolvedHomeUrl != null) return@LaunchedEffect
        resolvedHomeUrl = DoubanMovieResolver.resolveInitialUrl(movie.title, movie.year)
    }

    var webViewRef by remember(movie.id) { mutableStateOf<NestedPagerWebView?>(null) }
    var lastLoadedHomeUrl by remember(movie.id) { mutableStateOf<String?>(null) }
    var currentUrl by remember(movie.id) { mutableStateOf("") }
    var pageTitle by remember(movie.id) { mutableStateOf("") }
    var loadProgress by remember(movie.id) { mutableIntStateOf(0) }
    var isLoading by remember(movie.id) { mutableStateOf(false) }
    var canGoBack by remember(movie.id) { mutableStateOf(false) }
    var canGoForward by remember(movie.id) { mutableStateOf(false) }

    var searchEditing by remember(movie.id) { mutableStateOf(false) }
    var searchInput by remember(movie.id) { mutableStateOf("") }
    var searchEngine by remember { mutableStateOf(BrowserSearchEngine.DOUBAN) }
    val searchFocusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val reducedMotion = LocalReducedMotion.current
    val sideInset = if (splitLayout) Theme.Space.Medium else Theme.Space.Page
    val isDark = Theme.isDark

    fun closeSearchBar() {
        searchEditing = false
        focusManager.clearFocus()
        keyboard?.hide()
    }

    fun navigateToUrl(url: String) {
        val target = url.trim()
        if (target.isEmpty()) return
        closeSearchBar()
        val wv = webViewRef ?: return
        currentUrl = target
        wv.loadUrl(target)
    }

    fun submitSearch(overrideQuery: String? = null, overrideEngine: BrowserSearchEngine? = null) {
        val raw = (overrideQuery ?: searchInput).trim()
        if (raw.isEmpty()) {
            closeSearchBar()
            return
        }
        val engine = overrideEngine ?: searchEngine
        val target = resolveBrowserInputUrl(raw, engine)
        if (target.isNotEmpty()) navigateToUrl(target)
    }

    // 当焦点进出浏览器页时同步暂停/恢复 WebView 渲染并收起搜索输入与键盘。
    LaunchedEffect(browserFocused) {
        if (browserFocused) {
            runCatching { webViewRef?.onResume() }
        } else {
            if (searchEditing) closeSearchBar()
            runCatching {
                CookieManager.getInstance().flush()
                webViewRef?.onPause()
            }
        }
    }

    LaunchedEffect(searchEditing) {
        if (searchEditing) {
            runCatching { searchFocusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    // 浏览器聚焦时的系统返回键：先退出搜索栏 -> 再网页后退 -> 退到头时平滑滑回详情页（不误退播放页）。
    BackHandler(enabled = browserFocused) {
        val wv = webViewRef
        when {
            searchEditing -> closeSearchBar()
            wv != null && wv.canGoBack() -> wv.goBack()
            else -> onReturnToDetails()
        }
    }

    // 离开或切换影片时刷新 Cookie 持久化并安全释放 WebView。
    DisposableEffect(movie.id) {
        onDispose {
            runCatching { CookieManager.getInstance().flush() }
            webViewRef?.let { wv ->
                runCatching {
                    wv.stopLoading()
                    wv.webViewClient = WebViewClient()
                    wv.webChromeClient = null
                    wv.loadUrl("about:blank")
                    wv.onPause()
                    wv.destroy()
                }
            }
            webViewRef = null
        }
    }

    Column(
        modifier
            .imePadding()
            .padding(
                start = sideInset,
                end = sideInset,
                top = Theme.Space.Small,
                bottom = if (splitLayout) Theme.Space.Small else bottomPadding + Theme.Space.Small,
            ),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        // 顶部紧凑液态玻璃浏览器工具栏 + 搜索/地址栏
        val barShape = RoundedCornerShape(20.dp)
        AmbientGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = barShape,
            style = CatalogGlassStyle.SCROLL,
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 46.dp)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // 后退（网页后退，退到根时返回详情）
                    BrowserBarIconButton(
                        iconPath = Theme.IconPaths.Back,
                        description = if (canGoBack) "网页后退" else "返回影片详情",
                        onClick = {
                            val wv = webViewRef
                            when {
                                searchEditing -> closeSearchBar()
                                wv != null && wv.canGoBack() -> wv.goBack()
                                else -> onReturnToDetails()
                            }
                        },
                    )
                    if (canGoForward && !searchEditing) {
                        BrowserBarIconButton(
                            iconPath = Theme.IconPaths.Chevron,
                            description = "网页前进",
                            onClick = { webViewRef?.goForward() },
                        )
                    }
                    // 搜索 / 地址胶囊
                    val pillShape = RoundedCornerShape(Theme.Radius.Pill)
                    val displayLabel = formatBrowserDisplayLabel(pageTitle, currentUrl, cleanTitle)
                    Row(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 34.dp)
                            .clip(pillShape)
                            .background(Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.42f else 0.68f))
                            .border(
                                Theme.Space.Hairline,
                                if (searchEditing) Theme.Colors.Accent.copy(alpha = 0.7f)
                                else Theme.Colors.Border.copy(alpha = 0.45f),
                                pillShape,
                            )
                            .then(
                                if (searchEditing) Modifier else {
                                    Modifier.hapticClickable {
                                        searchInput = ""
                                        searchEditing = true
                                    }.semantics {
                                        role = Role.Button
                                        contentDescription = "搜索影片细节或输入网址，当前页面：$displayLabel"
                                    }
                                },
                            )
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AppIcon(
                            Theme.IconPaths.Search,
                            Modifier.size(14.dp),
                            tint = if (searchEditing) Theme.Colors.Accent else Theme.Colors.Muted,
                        )
                        if (searchEditing) {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (searchInput.isEmpty()) {
                                    AppText(
                                        "搜「$cleanTitle」细节或输入网址",
                                        style = Theme.Type.Caption,
                                        color = Theme.Colors.Muted,
                                        maxLines = 1,
                                    )
                                }
                                BasicTextField(
                                    value = searchInput,
                                    onValueChange = { searchInput = it },
                                    singleLine = true,
                                    textStyle = Theme.Type.Caption.copy(color = Theme.Colors.Text),
                                    cursorBrush = SolidColor(Theme.Colors.Accent),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(searchFocusRequester)
                                        .onFocusChanged { state ->
                                            if (!state.isFocused && searchEditing && !browserFocused) {
                                                searchEditing = false
                                            }
                                        },
                                )
                            }
                            if (searchInput.isNotEmpty()) {
                                Box(
                                    Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .hapticClickable { searchInput = "" }
                                        .semantics {
                                            role = Role.Button
                                            contentDescription = "清空输入"
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AppIcon(Theme.IconPaths.Close, Modifier.size(12.dp), tint = Theme.Colors.Muted)
                                }
                            }
                        } else {
                            AppText(
                                text = displayLabel,
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Text,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    if (searchEditing) {
                        Box(
                            Modifier
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                .background(Theme.Colors.Accent)
                                .hapticClickable { submitSearch() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .semantics {
                                    role = Role.Button
                                    contentDescription = "搜索"
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText("搜索", style = Theme.Type.Micro, color = Theme.Colors.OnAccent, maxLines = 1)
                        }
                    } else {
                        // 一键回到本片豆瓣页
                        val homeUrl = resolvedHomeUrl
                        if (homeUrl != null && !currentUrl.startsWith(homeUrl.substringBefore('?'))) {
                            BrowserBarIconButton(
                                iconPath = Theme.IconPaths.Home,
                                description = "回到本片豆瓣页",
                                onClick = { navigateToUrl(homeUrl) },
                            )
                        }
                        // 刷新 / 停止加载
                        BrowserBarIconButton(
                            iconPath = if (isLoading) Theme.IconPaths.Close else Theme.IconPaths.Refresh,
                            description = if (isLoading) "停止加载" else "刷新页面",
                            onClick = {
                                val wv = webViewRef ?: return@BrowserBarIconButton
                                if (isLoading) wv.stopLoading() else wv.reload()
                            },
                        )
                    }
                }
                // 顶部极细加载进度条
                if (isLoading && loadProgress in 1..99) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(Theme.Colors.Border.copy(alpha = 0.25f)),
                    ) {
                        Box(
                            Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(loadProgress / 100f)
                                .background(Theme.Colors.Accent),
                        )
                    }
                }
            }
        }

        // 搜索编辑态展开：搜索引擎切换 + 一键查影片细节快捷胶囊
        AnimatedVisibility(
            visible = searchEditing,
            enter = fadeIn(if (reducedMotion) snap() else AppleMotion.floatSnappy(false)),
            exit = fadeOut(if (reducedMotion) snap() else AppleMotion.floatSnappy(false)),
        ) {
            AmbientGlassSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                style = CatalogGlassStyle.SCROLL,
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        AppText("搜索源", style = Theme.Type.Micro, color = Theme.Colors.Muted)
                        BrowserSearchEngine.entries.forEach { engine ->
                            val selected = searchEngine == engine
                            val chipShape = RoundedCornerShape(Theme.Radius.Pill)
                            Box(
                                Modifier
                                    .heightIn(min = 28.dp)
                                    .clip(chipShape)
                                    .background(
                                        if (selected) Theme.Colors.AccentSurface
                                        else Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.32f else 0.52f),
                                    )
                                    .border(
                                        Theme.Space.Hairline,
                                        if (selected) Theme.Colors.Accent.copy(alpha = 0.65f)
                                        else Theme.Colors.Border.copy(alpha = 0.35f),
                                        chipShape,
                                    )
                                    .hapticClickable { searchEngine = engine }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText(
                                    engine.label,
                                    style = Theme.Type.Micro,
                                    color = if (selected) Theme.Colors.Accent else Theme.Colors.Secondary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    val quickScroll = rememberScrollState()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(quickScroll),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        resolvedHomeUrl?.let { home ->
                            BrowserQuickQueryChip("本片豆瓣页") { navigateToUrl(home) }
                        }
                        if (cleanTitle.isNotEmpty()) {
                            BrowserQuickQueryChip("豆瓣短评") {
                                submitSearch("$cleanTitle 影评", BrowserSearchEngine.DOUBAN)
                            }
                            BrowserQuickQueryChip("剧情细节解析") {
                                submitSearch("$cleanTitle 细节 解析", BrowserSearchEngine.BING)
                            }
                            BrowserQuickQueryChip("结局彩蛋") {
                                submitSearch("$cleanTitle 结局 彩蛋", BrowserSearchEngine.BING)
                            }
                            BrowserQuickQueryChip("演员角色表") {
                                submitSearch("$cleanTitle 演员表 角色", BrowserSearchEngine.BAIDU)
                            }
                        }
                    }
                }
            }
        }

        // 主网页容器
        val webShape = RoundedCornerShape(20.dp)
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(webShape)
                .background(Theme.Colors.Surface)
                .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.42f), webShape),
            contentAlignment = Alignment.Center,
        ) {
            val homeUrl = resolvedHomeUrl
            if (!activated || homeUrl == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(Theme.Space.Large),
                ) {
                    AppText(
                        if (cleanTitle.isNotEmpty()) "正在打开「$cleanTitle」豆瓣评分页…" else "正在打开豆瓣…",
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Secondary,
                    )
                    AppText(
                        "右滑可随时返回影片详情与选集",
                        style = Theme.Type.Micro,
                        color = Theme.Colors.Muted,
                    )
                }
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        NestedPagerWebView(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            isFocusable = true
                            isFocusableInTouchMode = true
                            val cookies = CookieManager.getInstance()
                            cookies.setAcceptCookie(true)
                            cookies.setAcceptThirdPartyCookies(this, true)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                loadsImagesAutomatically = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                setSupportZoom(true)
                                builtInZoomControls = true
                                displayZoomControls = false
                                setSupportMultipleWindows(false)
                                allowFileAccess = false
                                allowContentAccess = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                // 去掉 WebView 标记使豆瓣移动端登录流程与标准移动浏览器一致。
                                userAgentString = userAgentString.replace("; wv", "")
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    isAlgorithmicDarkeningAllowed = isDark
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val target = request?.url?.toString().orEmpty()
                                    val mainFrame = request?.isForMainFrame != false
                                    return when (val decision = sanitizeBrowserNavigationUrl(target)) {
                                        BrowserNavDecision.Allow -> false
                                        is BrowserNavDecision.RedirectTo -> {
                                            if (mainFrame) view?.loadUrl(decision.url)
                                            true
                                        }
                                        BrowserNavDecision.Block -> true
                                    }
                                }

                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    isLoading = true
                                    if (!url.isNullOrBlank()) currentUrl = url
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    isLoading = false
                                    loadProgress = 100
                                    if (!url.isNullOrBlank()) currentUrl = url
                                    val t = view?.title?.trim().orEmpty()
                                    if (t.isNotEmpty()) pageTitle = t
                                    canGoBack = view?.canGoBack() == true
                                    canGoForward = view?.canGoForward() == true
                                    runCatching { CookieManager.getInstance().flush() }
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress.coerceIn(0, 100)
                                    isLoading = newProgress in 1..99
                                }

                                override fun onReceivedTitle(view: WebView?, title: String?) {
                                    val t = title?.trim().orEmpty()
                                    if (t.isNotEmpty()) pageTitle = t
                                }
                            }
                            webViewRef = this
                            lastLoadedHomeUrl = homeUrl
                            currentUrl = homeUrl
                            loadUrl(homeUrl)
                        }
                    },
                    update = { view ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            view.settings.isAlgorithmicDarkeningAllowed = isDark
                        }
                        if (lastLoadedHomeUrl != homeUrl) {
                            lastLoadedHomeUrl = homeUrl
                            currentUrl = homeUrl
                            view.loadUrl(homeUrl)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun BrowserBarIconButton(
    iconPath: String,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(Theme.Radius.Pill))
            .alpha(if (enabled) 1f else 0.42f)
            .then(
                if (enabled) Modifier.hapticClickable(onClick = onClick) else Modifier,
            )
            .semantics {
                role = Role.Button
                contentDescription = description
            },
        contentAlignment = Alignment.Center,
    ) {
        AppIcon(iconPath, Modifier.size(16.dp), tint = Theme.Colors.Text)
    }
}

@Composable
private fun BrowserQuickQueryChip(label: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(Theme.Radius.Pill)
    Box(
        Modifier
            .heightIn(min = 30.dp)
            .clip(shape)
            .background(Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.36f else 0.58f))
            .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.42f), shape)
            .hapticClickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        AppText(label, style = Theme.Type.Micro, color = Theme.Colors.Text, maxLines = 1)
    }
}
