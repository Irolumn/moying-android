package com.moying.app

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

internal const val DANMAKU_PREFS_STORE = "moying-danmaku"
internal const val DanmakuPanel = "弹幕"

internal enum class DanmakuMode { SCROLL, TOP, BOTTOM }

@Immutable
internal data class DanmakuItem(
    val timeMillis: Long,
    val mode: DanmakuMode,
    val colorArgb: Int,
    val text: String,
    val fontScale: Float = 1f,
)

@Immutable
internal data class DanmakuTrack(
    val title: String,
    val sourceLabel: String,
    val items: List<DanmakuItem>,
)

@Immutable
internal data class DanmakuEpisodeCandidate(
    val episodeId: String,
    val animeTitle: String,
    val episodeTitle: String,
)

@Immutable
internal data class DanmakuConfig(
    val enabled: Boolean = true,
    val opacity: Float = 0.85f,
    val fontSizeSp: Float = 16f,
    val speedMultiplier: Float = 1f,
    val displayAreaFraction: Float = 0.50f,
    val showTopBottom: Boolean = true,
    val maxVisible: Int = 36,
    val serverUrl: String = "",
    val blockKeywords: String = "",
) {
    val parsedBlockWords: List<String>
        get() = blockKeywords.split(',', '，', '\n', ' ')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }

    companion object {
        val OpacityOptions = listOf(0.45f to "45%", 0.70f to "70%", 0.85f to "85%", 1f to "100%")
        val SizeOptions = listOf(14f to "小", 16f to "标准", 19f to "大")
        val SpeedOptions = listOf(0.75f to "慢", 1f to "标准", 1.35f to "快")
        val AreaOptions = listOf(0.28f to "1/4", 0.50f to "半屏", 0.75f to "3/4", 0.94f to "全屏")
    }
}

internal object DanmakuPreferences {
    private const val KeyEnabled = "enabled"
    private const val KeyOpacity = "opacity"
    private const val KeyFontSize = "font-size"
    private const val KeySpeed = "speed"
    private const val KeyArea = "area"
    private const val KeyTopBottom = "top-bottom"
    private const val KeyServer = "server-url"
    private const val KeyBlockWords = "block-words"

    fun read(context: Context): DanmakuConfig {
        val prefs = context.applicationContext.getSharedPreferences(DANMAKU_PREFS_STORE, Context.MODE_PRIVATE)
        return DanmakuConfig(
            enabled = prefs.getBoolean(KeyEnabled, true),
            opacity = prefs.getFloat(KeyOpacity, 0.85f).coerceIn(0.2f, 1f),
            fontSizeSp = prefs.getFloat(KeyFontSize, 16f).coerceIn(12f, 26f),
            speedMultiplier = prefs.getFloat(KeySpeed, 1f).coerceIn(0.5f, 2f),
            displayAreaFraction = prefs.getFloat(KeyArea, 0.50f).coerceIn(0.2f, 1f),
            showTopBottom = prefs.getBoolean(KeyTopBottom, true),
            serverUrl = prefs.getString(KeyServer, "").orEmpty().trim(),
            blockKeywords = prefs.getString(KeyBlockWords, "").orEmpty(),
        )
    }

    fun write(context: Context, config: DanmakuConfig) {
        context.applicationContext.getSharedPreferences(DANMAKU_PREFS_STORE, Context.MODE_PRIVATE).edit()
            .putBoolean(KeyEnabled, config.enabled)
            .putFloat(KeyOpacity, config.opacity.coerceIn(0.2f, 1f))
            .putFloat(KeyFontSize, config.fontSizeSp.coerceIn(12f, 26f))
            .putFloat(KeySpeed, config.speedMultiplier.coerceIn(0.5f, 2f))
            .putFloat(KeyArea, config.displayAreaFraction.coerceIn(0.2f, 1f))
            .putBoolean(KeyTopBottom, config.showTopBottom)
            .putString(KeyServer, config.serverUrl.trim())
            .putString(KeyBlockWords, config.blockKeywords)
            .apply()
    }
}

/**
 * 纯 Kotlin 弹幕多格式解析器（借鉴 open-ani/animeko 与 huangxd-/danmu_api 规范）：
 * 支持 Bilibili XML (`<d p="...">`)、弹弹play v2 JSON (`comments: [{p, m}]`)、
 * 通用 DPlayer/ArtPlayer JSON (`danmuku`/`data`) 以及 ASS 弹幕文件。
 */
internal object DanmakuParser {
    private const val MaxDanmakuBytes = 12 * 1024 * 1024
    private val BiliTagRegex = Regex("""<d\s+[^>]*p="([^"]+)"[^>]*>(.*?)</d>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val NumericEntityRegex = Regex("""&#(x?[0-9a-fA-F]+);""")

    fun parse(bytes: ByteArray, title: String, sourceLabel: String = "本地弹幕"): DanmakuTrack {
        val text = SubtitleParser.decodeBytes(bytes)
        return parseText(text, title, sourceLabel)
    }

    fun parseText(raw: String, title: String, sourceLabel: String = "弹幕"): DanmakuTrack {
        val trimmed = raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val items = when {
            trimmed.startsWith("<") -> parseBiliXml(trimmed)
            trimmed.startsWith("{") || trimmed.startsWith("[") -> parseJson(trimmed)
            trimmed.contains("[Events]") -> parseAssFallback(trimmed)
            else -> emptyList()
        }
        return DanmakuTrack(
            title = title.ifBlank { "弹幕" },
            sourceLabel = sourceLabel,
            items = items.sortedBy { it.timeMillis },
        )
    }

    fun loadFromUri(context: Context, uri: Uri): DanmakuTrack {
        val app = context.applicationContext
        val name = SubtitleParser.queryDisplayName(app, uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "本地弹幕"
        val stream = app.contentResolver.openInputStream(uri) ?: throw IOException("无法打开弹幕文件")
        val bytes = stream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                if (out.size() + read > MaxDanmakuBytes) throw IllegalArgumentException("弹幕文件过大（超过 12 MB）")
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
        val track = parse(bytes, name, "本地文件")
        if (track.items.isEmpty()) throw IllegalArgumentException("未在文件中识别到有效弹幕（支持 B站 XML / 弹弹play JSON / ASS）")
        return track
    }

    private fun parseBiliXml(xml: String): List<DanmakuItem> {
        val out = ArrayList<DanmakuItem>(512)
        for (match in BiliTagRegex.findAll(xml)) {
            val attrs = match.groupValues[1].split(',')
            if (attrs.size < 4) continue
            val sec = attrs[0].trim().toDoubleOrNull() ?: continue
            val modeCode = attrs[1].trim().toIntOrNull() ?: 1
            val fontSize = attrs[2].trim().toFloatOrNull() ?: 25f
            val rgb = attrs[3].trim().toLongOrNull() ?: 0xFFFFFFL
            val content = unescapeXml(match.groupValues[2]).replace('\n', ' ').trim()
            if (content.isEmpty() || sec < 0.0) continue
            val mode = when (modeCode) {
                4 -> DanmakuMode.BOTTOM
                5 -> DanmakuMode.TOP
                else -> DanmakuMode.SCROLL
            }
            out += DanmakuItem(
                timeMillis = (sec * 1000.0).toLong(),
                mode = mode,
                colorArgb = (0xFF000000L or (rgb and 0xFFFFFFL)).toInt(),
                text = content.take(120),
                fontScale = (fontSize / 25f).coerceIn(0.8f, 1.3f),
            )
        }
        return out
    }

    private fun parseJson(jsonText: String): List<DanmakuItem> {
        val out = ArrayList<DanmakuItem>(512)
        runCatching {
            if (jsonText.startsWith("[")) {
                parseArrayRows(JSONArray(jsonText), out)
                return out
            }
            val root = JSONObject(jsonText)
            // 1. 弹弹play / danmu_api 标准格式：{"comments": [{"p": "time,mode,color,user", "m": "text"}]}
            root.optJSONArray("comments")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val p = obj.optString("p").split(',')
                    val msg = obj.optString("m").replace('\n', ' ').trim()
                    if (p.size < 3 || msg.isEmpty()) continue
                    val sec = p[0].trim().toDoubleOrNull() ?: continue
                    val modeCode = p[1].trim().toIntOrNull() ?: 1
                    val rgb = p[2].trim().toLongOrNull() ?: 0xFFFFFFL
                    val mode = when (modeCode) {
                        4 -> DanmakuMode.BOTTOM
                        5 -> DanmakuMode.TOP
                        else -> DanmakuMode.SCROLL
                    }
                    out += DanmakuItem(
                        timeMillis = (sec * 1000.0).toLong().coerceAtLeast(0L),
                        mode = mode,
                        colorArgb = (0xFF000000L or (rgb and 0xFFFFFFL)).toInt(),
                        text = msg.take(120),
                    )
                }
                if (out.isNotEmpty()) return out
            }
            // 2. 通用 DPlayer / ArtPlayer JSON 格式：{"danmuku": [[time, pos, color, author, text]]} 或 {"data": [...]}
            val rows = root.optJSONArray("danmuku") ?: root.optJSONArray("data") ?: root.optJSONArray("danmaku")
            if (rows != null) parseArrayRows(rows, out)
        }
        return out
    }

    private fun parseArrayRows(arr: JSONArray, out: MutableList<DanmakuItem>) {
        for (i in 0 until arr.length()) {
            val row = arr.optJSONArray(i)
            if (row != null && row.length() >= 5) {
                val sec = row.optDouble(0, -1.0)
                if (sec < 0.0) continue
                val posRaw = row.optString(1).lowercase(Locale.ROOT)
                val mode = when {
                    posRaw == "top" || posRaw == "5" || posRaw == "1" -> DanmakuMode.TOP
                    posRaw == "bottom" || posRaw == "4" || posRaw == "2" -> DanmakuMode.BOTTOM
                    else -> DanmakuMode.SCROLL
                }
                val color = parseColorFlexible(row.optString(2))
                val msg = row.optString(4).replace('\n', ' ').trim()
                if (msg.isNotEmpty()) {
                    out += DanmakuItem(
                        timeMillis = (sec * 1000.0).toLong(),
                        mode = mode,
                        colorArgb = color,
                        text = msg.take(120),
                    )
                }
                continue
            }
            val obj = arr.optJSONObject(i) ?: continue
            val sec = obj.optDouble("time", -1.0)
            val msg = obj.optString("text", obj.optString("m")).replace('\n', ' ').trim()
            if (sec >= 0.0 && msg.isNotEmpty()) {
                val posRaw = obj.optString("type", obj.optString("mode")).lowercase(Locale.ROOT)
                val mode = when {
                    posRaw == "top" || posRaw == "5" -> DanmakuMode.TOP
                    posRaw == "bottom" || posRaw == "4" -> DanmakuMode.BOTTOM
                    else -> DanmakuMode.SCROLL
                }
                out += DanmakuItem(
                    timeMillis = (sec * 1000.0).toLong(),
                    mode = mode,
                    colorArgb = parseColorFlexible(obj.optString("color")),
                    text = msg.take(120),
                )
            }
        }
    }

    private fun parseAssFallback(raw: String): List<DanmakuItem> =
        SubtitleParser.parseText(raw, "danmaku.ass").cues.map { cue ->
            DanmakuItem(
                timeMillis = cue.startMillis,
                mode = DanmakuMode.SCROLL,
                colorArgb = 0xFFFFFFFF.toInt(),
                text = cue.text.replace('\n', ' ').take(120),
            )
        }

    private fun parseColorFlexible(raw: String): Int {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return 0xFFFFFFFF.toInt()
        if (cleaned.startsWith("#")) {
            val hex = cleaned.removePrefix("#")
            val parsed = hex.toLongOrNull(16) ?: return 0xFFFFFFFF.toInt()
            return (0xFF000000L or (parsed and 0xFFFFFFL)).toInt()
        }
        val dec = cleaned.toLongOrNull() ?: return 0xFFFFFFFF.toInt()
        return (0xFF000000L or (dec and 0xFFFFFFL)).toInt()
    }

    private fun unescapeXml(value: String): String {
        val basic = value
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
        return NumericEntityRegex.replace(basic) { match ->
            val token = match.groupValues[1]
            val code = if (token.startsWith("x", ignoreCase = true)) {
                token.substring(1).toIntOrNull(16)
            } else {
                token.toIntOrNull(10)
            }
            if (code != null && code in 32..0x10FFFF) String(Character.toChars(code)) else ""
        }
    }

    /** 二分查找当前时间窗口内活跃弹幕，保证拖动进度条后画面瞬间对齐、无滞留。 */
    fun activeWindow(
        items: List<DanmakuItem>,
        positionMillis: Long,
        scrollDurationMillis: Long,
        staticDurationMillis: Long,
        showTopBottom: Boolean,
        blockWords: List<String>,
        maxVisible: Int,
    ): List<DanmakuItem> {
        if (items.isEmpty()) return emptyList()
        val windowStart = (positionMillis - maxOf(scrollDurationMillis, staticDurationMillis)).coerceAtLeast(0L)
        var low = 0
        var high = items.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (items[mid].timeMillis < windowStart) low = mid + 1 else high = mid
        }
        val active = ArrayList<DanmakuItem>(minOf(maxVisible, 48))
        var idx = low
        while (idx < items.size) {
            val item = items[idx++]
            if (item.timeMillis > positionMillis) break
            val life = if (item.mode == DanmakuMode.SCROLL) scrollDurationMillis else staticDurationMillis
            if (positionMillis - item.timeMillis > life) continue
            if (!showTopBottom && item.mode != DanmakuMode.SCROLL) continue
            if (blockWords.isNotEmpty()) {
                val lower = item.text.lowercase(Locale.ROOT)
                if (blockWords.any { it in lower }) continue
            }
            active += item
            if (active.size >= maxVisible) break
        }
        return active
    }
}

/**
 * 第三方弹幕源客户端：兼容弹弹play Open API v2 及自建 danmu_api 代理，
 * 同时支持直链 `.xml` / `.json` 弹幕地址拉取。
 */
internal object DanmakuSourceClient {
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    fun normalizeBaseUrl(raw: String): String =
        raw.trim().trimEnd('/')

    fun isDirectDanmakuUrl(raw: String): Boolean {
        val lower = raw.trim().lowercase(Locale.ROOT)
        return lower.endsWith(".xml") || lower.endsWith(".json") || lower.contains("/api/v2/comment/") || lower.contains("format=xml") || lower.contains("format=json")
    }

    fun searchEpisodes(rawServerUrl: String, keyword: String): List<DanmakuEpisodeCandidate> {
        val base = normalizeBaseUrl(rawServerUrl)
        val cleanKeyword = keyword.trim()
        if (base.isEmpty() || cleanKeyword.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(cleanKeyword, "UTF-8")
        val url = "$base/api/v2/search/episodes?anime=$encoded"
        val body = downloadText(url)
        val root = JSONObject(body)
        val animes = root.optJSONArray("animes") ?: return emptyList()
        val results = ArrayList<DanmakuEpisodeCandidate>()
        for (i in 0 until animes.length()) {
            val anime = animes.optJSONObject(i) ?: continue
            val animeTitle = anime.optString("animeTitle").trim()
            val episodes = anime.optJSONArray("episodes") ?: continue
            for (j in 0 until episodes.length()) {
                val ep = episodes.optJSONObject(j) ?: continue
                val epId = ep.optString("episodeId").trim().ifBlank { ep.optLong("episodeId", 0L).takeIf { it > 0L }?.toString().orEmpty() }
                val epTitle = ep.optString("episodeTitle").trim()
                if (epId.isNotEmpty()) {
                    results += DanmakuEpisodeCandidate(epId, animeTitle, epTitle.ifBlank { "正片" })
                }
            }
        }
        return results
    }

    fun fetchEpisodeComments(rawServerUrl: String, candidate: DanmakuEpisodeCandidate): DanmakuTrack {
        val base = normalizeBaseUrl(rawServerUrl)
        val url = "$base/api/v2/comment/${candidate.episodeId}?withRelated=true&format=json"
        val body = downloadText(url)
        val label = listOf(candidate.animeTitle, candidate.episodeTitle).filter { it.isNotBlank() }.joinToString(" · ")
        val track = DanmakuParser.parseText(body, label, "第三方弹幕源")
        if (track.items.isEmpty()) throw IOException("该剧集暂无可用弹幕")
        return track
    }

    fun fetchDirectUrl(rawUrl: String): DanmakuTrack {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            throw IllegalArgumentException("请输入以 http:// 或 https:// 开头的弹幕地址")
        }
        val body = downloadText(trimmed)
        val track = DanmakuParser.parseText(body, trimmed.substringAfterLast('/').ifBlank { "网络弹幕" }, "直链弹幕")
        if (track.items.isEmpty()) throw IOException("未从该地址解析到有效弹幕")
        return track
    }

    private fun downloadText(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json, application/xml, text/xml, */*")
            .header("User-Agent", "Moying-Android/2.2")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("弹幕接口返回 HTTP ${resp.code}")
            val bytes = resp.body?.bytes() ?: throw IOException("弹幕响应为空")
            return SubtitleParser.decodeBytes(bytes)
        }
    }
}

/**
 * 纯 Jetpack Compose Canvas 弹幕叠加层（借鉴 open-ani/animeko 帧时钟机制）：
 * 仅在播放中且存在活跃弹幕时运行 60fps 帧同步，暂停/隐藏/减弱动画时自动释放 GPU 绘制。
 */
@Composable
internal fun DanmakuOverlay(
    track: DanmakuTrack?,
    config: DanmakuConfig,
    positionMillis: Long,
    isPlaying: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    if (track == null || !config.enabled || track.items.isEmpty()) return
    val reducedMotion = LocalReducedMotion.current
    val density = LocalDensity.current
    val scrollDurationMs = (8_500L / config.speedMultiplier).toLong().coerceIn(3_500L, 14_000L)
    val staticDurationMs = 4_000L
    val blockWords = remember(config.blockKeywords) { config.parsedBlockWords }

    // 在 500ms 播放器轮询之间用真实帧时钟平滑插值毫秒时间，让滚动弹幕丝滑无阶梯抖动。
    var anchorPos by remember(track) { mutableLongStateOf(positionMillis) }
    var anchorFrameNs by remember(track) { mutableLongStateOf(System.nanoTime()) }
    var renderTimeMillis by remember(track) { mutableLongStateOf(positionMillis) }

    LaunchedEffect(positionMillis, isPlaying) {
        anchorPos = positionMillis
        anchorFrameNs = System.nanoTime()
        if (!isPlaying) renderTimeMillis = positionMillis
    }

    LaunchedEffect(track, isPlaying, active, config.enabled, reducedMotion) {
        if (!isPlaying || !active || !config.enabled) {
            renderTimeMillis = anchorPos
            return@LaunchedEffect
        }
        while (true) {
            withFrameNanos { frameNs ->
                val elapsedMs = ((frameNs - anchorFrameNs) / 1_000_000L).coerceIn(0L, 1_200L)
                renderTimeMillis = anchorPos + elapsedMs
            }
        }
    }

    val fillPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val strokePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }

    val textSizePx = with(density) { config.fontSizeSp.dp.toPx() }
    val strokePx = with(density) { 2.2.dp.toPx() }
    val rowPaddingPx = with(density) { 6.dp.toPx() }
    val topMarginPx = with(density) { 10.dp.toPx() }

    Canvas(modifier = modifier.fillMaxSize()) {
        val nowMs = renderTimeMillis
        val visible = DanmakuParser.activeWindow(
            items = track.items,
            positionMillis = nowMs,
            scrollDurationMillis = scrollDurationMs,
            staticDurationMillis = staticDurationMs,
            showTopBottom = config.showTopBottom,
            blockWords = blockWords,
            maxVisible = config.maxVisible,
        )
        if (visible.isEmpty()) return@Canvas

        val lineHeight = textSizePx + rowPaddingPx
        val usableHeight = (size.height * config.displayAreaFraction).coerceAtLeast(lineHeight)
        val laneCount = (usableHeight / lineHeight).toInt().coerceIn(2, 16)
        val alphaInt = (config.opacity * 255f).toInt().coerceIn(32, 255)
        val strokeAlphaInt = (config.opacity * 220f).toInt().coerceIn(28, 220)

        // 简易轨道占用表：按开始时间稳定分配轨道，避免同行字叠字。
        val scrollLaneRightEdge = FloatArray(laneCount) { -Float.MAX_VALUE }
        val topLaneUsed = BooleanArray(laneCount)
        val bottomLaneUsed = BooleanArray(laneCount)

        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            for (item in visible) {
                val scaledTextPx = textSizePx * item.fontScale
                fillPaint.textSize = scaledTextPx
                strokePaint.textSize = scaledTextPx
                strokePaint.strokeWidth = strokePx
                fillPaint.color = (item.colorArgb and 0x00FFFFFF) or (alphaInt shl 24)
                strokePaint.color = (0x000000) or (strokeAlphaInt shl 24)

                val textWidth = fillPaint.measureText(item.text)
                when (item.mode) {
                    DanmakuMode.SCROLL -> {
                        val progress = ((nowMs - item.timeMillis).toFloat() / scrollDurationMs.toFloat()).coerceIn(0f, 1f)
                        val x = size.width - (size.width + textWidth) * progress
                        val rightEdge = x + textWidth + 24f
                        val preferred = abs((item.timeMillis / 137L).toInt()) % laneCount
                        var lane = -1
                        for (offset in 0 until laneCount) {
                            val candidate = (preferred + offset) % laneCount
                            if (scrollLaneRightEdge[candidate] <= x) {
                                lane = candidate
                                break
                            }
                        }
                        if (lane < 0) continue
                        scrollLaneRightEdge[lane] = rightEdge
                        val baselineY = topMarginPx + (lane + 1) * lineHeight - rowPaddingPx * 0.5f
                        native.drawText(item.text, x, baselineY, strokePaint)
                        native.drawText(item.text, x, baselineY, fillPaint)
                    }
                    DanmakuMode.TOP -> {
                        val lane = topLaneUsed.indexOfFirst { !it }
                        if (lane < 0) continue
                        topLaneUsed[lane] = true
                        val x = ((size.width - textWidth) * 0.5f).coerceAtLeast(8f)
                        val baselineY = topMarginPx + (lane + 1) * lineHeight - rowPaddingPx * 0.5f
                        native.drawText(item.text, x, baselineY, strokePaint)
                        native.drawText(item.text, x, baselineY, fillPaint)
                    }
                    DanmakuMode.BOTTOM -> {
                        val lane = bottomLaneUsed.indexOfFirst { !it }
                        if (lane < 0) continue
                        bottomLaneUsed[lane] = true
                        val x = ((size.width - textWidth) * 0.5f).coerceAtLeast(8f)
                        val baselineY = size.height - topMarginPx - lane * lineHeight - rowPaddingPx
                        if (baselineY < lineHeight) continue
                        native.drawText(item.text, x, baselineY, strokePaint)
                        native.drawText(item.text, x, baselineY, fillPaint)
                    }
                }
            }
        }
    }
}

private enum class DanmakuPanelTab(val label: String) {
    SOURCE("弹幕源"),
    STYLE("显示设置"),
}

@Composable
internal fun DanmakuPanelContent(
    movieTitle: String,
    track: DanmakuTrack?,
    notice: String?,
    config: DanmakuConfig,
    searching: Boolean,
    candidates: List<DanmakuEpisodeCandidate>,
    onConfigChange: (DanmakuConfig) -> Unit,
    onImportLocal: () -> Unit,
    onClearTrack: () -> Unit,
    onSearchOnline: (serverUrl: String, keyword: String) -> Unit,
    onLoadDirectUrl: (url: String) -> Unit,
    onSelectCandidate: (serverUrl: String, candidate: DanmakuEpisodeCandidate) -> Unit,
) {
    var activeTab by remember { mutableStateOf(DanmakuPanelTab.SOURCE) }
    var serverDraft by remember(config.serverUrl) { mutableStateOf(config.serverUrl) }
    var keywordDraft by remember(movieTitle) { mutableStateOf(movieTitle) }
    var blockDraft by remember(config.blockKeywords) { mutableStateOf(config.blockKeywords) }

    Column(
        Modifier.fillMaxWidth().padding(Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            DanmakuPanelTab.entries.forEach { tab ->
                PlayerChip(tab.label, { activeTab = tab }, selected = activeTab == tab, modifier = Modifier.weight(1f))
            }
        }

        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            when (activeTab) {
                DanmakuPanelTab.SOURCE -> {
                    MoyingSwitch(
                        label = "显示弹幕",
                        subtitle = if (track != null) "已加载「${track.title}」· ${track.items.size} 条" else "支持第三方弹弹play 兼容接口与本地 XML / JSON",
                        checked = config.enabled,
                        onCheckedChange = { onConfigChange(config.copy(enabled = it)) },
                        horizontalPadding = Theme.Space.None,
                        verticalPadding = Theme.Space.XSmall,
                    )

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        ActionButton("导入本地弹幕", onImportLocal, Modifier.weight(1f))
                        if (track != null) {
                            ActionButton("清空", onClearTrack, Modifier.weight(0.55f), primary = false)
                        }
                    }

                    SettingsDivider()
                    AppText("第三方兼容弹幕源（弹弹play / danmu_api / 直链）", style = Theme.Type.Label)
                    DanmakuTextField(
                        value = serverDraft,
                        placeholder = "输入弹幕源地址，如 https://danmu.example.com 或 .xml/.json 直链",
                        onValueChange = { serverDraft = it },
                    )
                    DanmakuTextField(
                        value = keywordDraft,
                        placeholder = "输入片名搜索剧集弹幕",
                        onValueChange = { keywordDraft = it },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        ActionButton(
                            label = if (searching) "加载中…" else if (DanmakuSourceClient.isDirectDanmakuUrl(serverDraft)) "拉取直链弹幕" else "搜索剧集弹幕",
                            onClick = {
                                val trimmed = serverDraft.trim()
                                onConfigChange(config.copy(serverUrl = trimmed))
                                if (DanmakuSourceClient.isDirectDanmakuUrl(trimmed)) {
                                    onLoadDirectUrl(trimmed)
                                } else {
                                    onSearchOnline(trimmed, keywordDraft)
                                }
                            },
                            modifier = Modifier.weight(1f),
                            enabled = !searching && serverDraft.isNotBlank(),
                            primary = false,
                        )
                    }

                    if (!notice.isNullOrBlank()) {
                        AppText(notice, style = Theme.Type.Caption, color = Theme.Colors.Accent)
                    }

                    if (candidates.isNotEmpty()) {
                        AppText("匹配到 ${candidates.size} 个剧集 · 点击加载弹幕", style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                            candidates.take(25).forEach { cand ->
                                PlayerChip(
                                    text = "${cand.animeTitle} · ${cand.episodeTitle}",
                                    onClick = { onSelectCandidate(serverDraft.trim(), cand) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }

                DanmakuPanelTab.STYLE -> {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        AppText("透明度", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
                        DanmakuConfig.OpacityOptions.forEach { (value, label) ->
                            PlayerChip(label, { onConfigChange(config.copy(opacity = value)) }, selected = abs(config.opacity - value) < 0.03f)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        AppText("字号", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
                        DanmakuConfig.SizeOptions.forEach { (value, label) ->
                            PlayerChip(label, { onConfigChange(config.copy(fontSizeSp = value)) }, selected = abs(config.fontSizeSp - value) < 0.5f)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        AppText("速度", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
                        DanmakuConfig.SpeedOptions.forEach { (value, label) ->
                            PlayerChip(label, { onConfigChange(config.copy(speedMultiplier = value)) }, selected = abs(config.speedMultiplier - value) < 0.05f)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        AppText("区域", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
                        DanmakuConfig.AreaOptions.forEach { (value, label) ->
                            PlayerChip(label, { onConfigChange(config.copy(displayAreaFraction = value)) }, selected = abs(config.displayAreaFraction - value) < 0.05f)
                        }
                    }
                    MoyingSwitch(
                        label = "显示顶部 / 底部固定弹幕",
                        subtitle = "关闭后仅保留滚动弹幕，减少遮挡字幕",
                        checked = config.showTopBottom,
                        onCheckedChange = { onConfigChange(config.copy(showTopBottom = it)) },
                        horizontalPadding = Theme.Space.None,
                        verticalPadding = Theme.Space.XSmall,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                        AppText("屏蔽关键词（逗号或空格分隔）", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                        DanmakuTextField(
                            value = blockDraft,
                            placeholder = "如：剧透, 第一, 打卡",
                            onValueChange = {
                                blockDraft = it
                                onConfigChange(config.copy(blockKeywords = it))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DanmakuTextField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
) {
    val inputShape = RoundedCornerShape(Theme.Radius.Control)
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(inputShape)
            .background(Theme.Glass.FieldFill)
            .border(Theme.Space.Hairline, Theme.Colors.Border, inputShape)
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            AppText(placeholder, style = Theme.Type.Caption, color = Theme.Colors.Muted, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = Theme.Type.Caption.copy(color = Theme.Colors.Text),
            cursorBrush = SolidColor(Theme.Colors.Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
