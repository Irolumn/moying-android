package com.moying.app

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.net.URLEncoder
import java.util.Locale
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

private val DoubanBracketNoiseRegex = Regex("""[\[【(（]([^\]】)）]{0,24})[\]】)）]""")
private val DoubanQualityNoiseRegex = Regex(
    """(?i)\b(4k|2160p|1080p|720p|480p|hd|bd|tc|ts|cam|hdr|dv|web-dl|webrip|bluray|remux|x264|x265|hevc|aac)\b""",
)
private val DoubanCnTagNoiseRegex = Regex(
    """(蓝光|超清|高清|抢先版|未删减|完整版|无删减|全集|国语中字|粤语中字|国粤双语|国语|粤语|中字|双语|字幕版|配音版|更新至\d+集?)""",
)
private val DoubanWhitespaceRegex = Regex("""\s+""")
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

internal fun directFilmUrl(input: String): String? {
    val lower = input.lowercase(Locale.ROOT)
    if (lower.startsWith("http://") || lower.startsWith("https://")) return input
    return if (BareDomainRegex.matches(input)) "https://$input" else null
}

internal fun resolveBrowserInputUrl(rawInput: String, engine: BrowserSearchEngine): String {
    val input = rawInput.trim()
    if (input.isEmpty()) return ""
    directFilmUrl(input)?.let { return it }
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

/** 支持在 Compose HorizontalPager 内丝滑纵滑与左边缘右滑返回详情的 WebView。 */
@SuppressLint("ViewConstructor")
internal class NestedPagerWebView(context: Context) : WebView(context) {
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
            MotionEvent.ACTION_POINTER_DOWN -> {
                axisDecision = 1
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (axisDecision == 0 && event.pointerCount == 1) {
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

@Composable
internal fun BrowserBarIconButton(
    iconPath: String,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Box(
        Modifier
            .size(42.dp)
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
        AppIcon(iconPath, Modifier.size(18.dp), tint = Theme.Colors.Text)
    }
}
