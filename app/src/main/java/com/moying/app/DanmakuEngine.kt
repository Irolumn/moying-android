package com.moying.app

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import kotlin.math.abs

internal const val DANMAKU_PREFS_STORE = "moying-danmaku"
internal const val DanmakuPanel = "弹幕"

private fun durationMillis(seconds: Double): Long =
    if (seconds > 0.0 && seconds <= 86_400.0) (seconds * 1000.0).toLong() else 0L

internal enum class DanmakuMode { SCROLL, TOP, BOTTOM }

/** 内置公开弹幕源预设（零配置开箱即用，借鉴 huangxd-/danmu_api 与 jellyfin-plugin-danmu 直连官方公开接口）。 */
internal enum class DanmakuSourcePreset(
    val id: String,
    val label: String,
    val subtitle: String,
) {
    AUTO("auto", "全网公开源", "哔哩哔哩 · 腾讯视频 · 爱奇艺，可加入自定义源"),
    BILIBILI("bilibili", "哔哩哔哩", "番剧、国创、电影与纪录片（单次拉取全集 XML）"),
    TENCENT("tencent", "腾讯视频", "热播国产剧、电影与国漫官方弹幕"),
    IQIYI("iqiyi", "爱奇艺", "热播剧集、电影与综艺官方弹幕"),
    CUSTOM("custom", "自定义源", "兼容弹弹play v2、danmu_api，支持多源搜索");

    companion object {
        fun fromId(raw: String?): DanmakuSourcePreset =
            entries.firstOrNull { it.id == raw } ?: AUTO
    }
}

internal enum class DanmakuProviderKind {
    BILIBILI_CID,
    BILIBILI_BVID,
    TENCENT_VID,
    IQIYI_TVID,
    DANDANPLAY,
}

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
    val durationMs: Long = 0,
)

@Immutable
internal data class DanmakuEpisodeCandidate(
    val episodeId: String,
    val animeTitle: String,
    val episodeTitle: String,
    val provider: DanmakuProviderKind = DanmakuProviderKind.DANDANPLAY,
    val sourceBadge: String = "",
    val episodeNumber: Int? = null,
    val server: String = "",
    val durationMs: Long = 0,
    val autoMatch: Boolean = false,
) {
    val displayLabel: String
        get() {
            val prefix = if (sourceBadge.isNotBlank()) "[$sourceBadge] " else ""
            val body = listOf(animeTitle, episodeTitle).filter { it.isNotBlank() }.joinToString(" · ")
            return "$prefix$body"
        }
}

@Immutable
internal data class DanmakuConfig(
    val enabled: Boolean = true,
    val opacity: Float = 0.85f,
    val fontSizeSp: Float = 16f,
    val speedMultiplier: Float = 1f,
    val displayAreaFraction: Float = 0.50f,
    val showTopBottom: Boolean = true,
    val maxVisible: Int = 36,
    val sourcePreset: DanmakuSourcePreset = DanmakuSourcePreset.AUTO,
    val serverUrl: String = "",
    val includeCustomInAuto: Boolean = false,
    val blockKeywords: String = "",
    val offsetMillis: Long = 0L,
) {
    val parsedBlockWords: List<String>
        get() = blockKeywords.split(',', '，', '\n', ' ')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }

    companion object {
        const val MaxAbsOffsetMillis = 30_000L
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
    private const val KeyPreset = "source-preset"
    private const val KeyServer = "server-url"
    private const val KeyJoinAuto = "join-auto"
    private const val KeyBlockWords = "block-words"
    private const val KeyOffsetMillis = "offset-millis"

    fun read(context: Context): DanmakuConfig {
        val prefs = context.applicationContext.getSharedPreferences(DANMAKU_PREFS_STORE, Context.MODE_PRIVATE)
        val serverUrl = prefs.getString(KeyServer, "").orEmpty().trim()
        val storedPreset = prefs.getString(KeyPreset, null)
        val preset = when {
            storedPreset != null -> DanmakuSourcePreset.fromId(storedPreset)
            serverUrl.isNotEmpty() -> DanmakuSourcePreset.CUSTOM
            else -> DanmakuSourcePreset.AUTO
        }
        return DanmakuConfig(
            enabled = prefs.getBoolean(KeyEnabled, true),
            opacity = prefs.getFloat(KeyOpacity, 0.85f).coerceIn(0.2f, 1f),
            fontSizeSp = prefs.getFloat(KeyFontSize, 16f).coerceIn(12f, 26f),
            speedMultiplier = prefs.getFloat(KeySpeed, 1f).coerceIn(0.5f, 2f),
            displayAreaFraction = prefs.getFloat(KeyArea, 0.50f).coerceIn(0.2f, 1f),
            showTopBottom = prefs.getBoolean(KeyTopBottom, true),
            sourcePreset = preset,
            serverUrl = serverUrl,
            includeCustomInAuto = prefs.getBoolean(KeyJoinAuto, false),
            blockKeywords = prefs.getString(KeyBlockWords, "").orEmpty(),
            offsetMillis = prefs.getLong(KeyOffsetMillis, 0L)
                .coerceIn(-DanmakuConfig.MaxAbsOffsetMillis, DanmakuConfig.MaxAbsOffsetMillis),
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
            .putString(KeyPreset, config.sourcePreset.id)
            .putString(KeyServer, config.serverUrl.trim())
            .putBoolean(KeyJoinAuto, config.includeCustomInAuto)
            .putString(KeyBlockWords, config.blockKeywords)
            .putLong(
                KeyOffsetMillis,
                config.offsetMillis.coerceIn(-DanmakuConfig.MaxAbsOffsetMillis, DanmakuConfig.MaxAbsOffsetMillis),
            )
            .apply()
    }
}

/**
 * 纯 Kotlin 弹幕多格式解析器（借鉴 open-ani/animeko 与 huangxd-/danmu_api 规范）：
 * 支持 Bilibili XML (`<d p="...">`)、爱奇艺 XML (`<bulletInfo>`)、
 * 弹弹play v2 JSON (`comments: [{p, m}]`)、通用 DPlayer/ArtPlayer JSON 以及 ASS 弹幕文件，
 * 并内置 GZIP / Zlib / Raw-DEFLATE (RFC 1951) 通用解压。
 */
internal object DanmakuParser {
    private const val MaxDanmakuBytes = 12 * 1024 * 1024
    private val BiliTagRegex = Regex("""<d\s+[^>]*p="([^"]+)"[^>]*>(.*?)</d>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val IqiyiBulletRegex = Regex("""<bulletInfo>(.*?)</bulletInfo>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val IqiyiContentRegex = Regex("""<content>(.*?)</content>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val IqiyiShowTimeRegex = Regex("""<showTime>([^<]+)</showTime>""", RegexOption.IGNORE_CASE)
    private val IqiyiColorRegex = Regex("""<color>([^<]+)</color>""", RegexOption.IGNORE_CASE)
    private val IqiyiPosRegex = Regex("""<position>([^<]+)</position>""", RegexOption.IGNORE_CASE)
    private val NumericEntityRegex = Regex("""&#(x?[0-9a-fA-F]+);""")

    fun decompressBytes(bytes: ByteArray, contentEncoding: String? = null): ByteArray {
        if (bytes.size < 2) return bytes
        val encoding = contentEncoding.orEmpty().lowercase(Locale.ROOT)
        // 1. GZIP magic 0x1F 0x8B
        if ((bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) || "gzip" in encoding) {
            runCatching {
                return readBounded(GZIPInputStream(ByteArrayInputStream(bytes)))
            }
        }
        // 2. If already plain XML/JSON text, skip decompression
        if ("deflate" !in encoding && looksLikePlainText(bytes)) return bytes
        // 3. Zlib header (0x78 ...) -> standard deflate first, then raw deflate
        if (bytes[0] == 0x78.toByte()) {
            inflateWithCap(bytes, nowrap = false)?.let { return it }
        }
        // 4. Raw DEFLATE (RFC 1951, used by comment.bilibili.com / list.so)
        inflateWithCap(bytes, nowrap = true)?.let { return it }
        inflateWithCap(bytes, nowrap = false)?.let { return it }
        return bytes
    }

    private fun looksLikePlainText(bytes: ByteArray): Boolean {
        var idx = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            idx = 3
        }
        while (idx < bytes.size && idx < 64) {
            val c = bytes[idx].toInt() and 0xFF
            if (c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code) {
                idx++
            } else {
                return c == '<'.code || c == '{'.code || c == '['.code
            }
        }
        return false
    }

    internal fun readBounded(stream: java.io.InputStream): ByteArray = stream.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val read = input.read(buf)
            if (read < 0) break
            if (out.size() + read > MaxDanmakuBytes) throw IOException("弹幕数据超过 12 MiB")
            out.write(buf, 0, read)
        }
        out.toByteArray()
    }

    private fun inflateWithCap(bytes: ByteArray, nowrap: Boolean): ByteArray? {
        val inflater = Inflater(nowrap)
        return try {
            inflater.setInput(bytes)
            val out = ByteArrayOutputStream(minOf(bytes.size * 4, 256 * 1024))
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                } else {
                    if (out.size() + count > MaxDanmakuBytes) break
                    out.write(buf, 0, count)
                }
            }
            out.toByteArray().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        } finally {
            inflater.end()
        }
    }

    fun parse(bytes: ByteArray, title: String, sourceLabel: String = "本地弹幕"): DanmakuTrack {
        val plain = decompressBytes(bytes)
        val text = SubtitleParser.decodeBytes(plain)
        return parseText(text, title, sourceLabel)
    }

    fun parseText(raw: String, title: String, sourceLabel: String = "弹幕"): DanmakuTrack {
        val trimmed = raw.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        var durationMs = 0L
        val items = when {
            trimmed.startsWith("<") -> {
                if (trimmed.contains("<bulletInfo>", ignoreCase = true)) {
                    parseIqiyiBulletXml(trimmed, maxItems = 6000)
                } else {
                    parseBiliXml(trimmed)
                }
            }
            trimmed.startsWith("{") || trimmed.startsWith("[") -> parseJson(trimmed) { durationMs = it }
            trimmed.contains("[Events]") -> parseAssFallback(trimmed)
            else -> emptyList()
        }
        return DanmakuTrack(
            title = title.ifBlank { "弹幕" },
            sourceLabel = sourceLabel,
            items = items.sortedBy { it.timeMillis },
            durationMs = durationMs,
        )
    }

    fun loadFromUri(context: Context, uri: Uri): DanmakuTrack {
        val app = context.applicationContext
        val name = SubtitleParser.queryDisplayName(app, uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "本地弹幕"
        val stream = app.contentResolver.openInputStream(uri) ?: throw IOException("无法打开弹幕文件")
        val bytes = stream.use { input ->
            val out = ByteArrayOutputStream()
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

    internal fun parseIqiyiBulletXml(xml: String, maxItems: Int = 260): List<DanmakuItem> {
        val raw = ArrayList<DanmakuItem>(512)
        for (match in IqiyiBulletRegex.findAll(xml)) {
            val block = match.groupValues[1]
            val contentRaw = IqiyiContentRegex.find(block)?.groupValues?.get(1) ?: continue
            val content = unescapeXml(contentRaw).replace('\n', ' ').trim()
            if (content.isEmpty()) continue
            val sec = IqiyiShowTimeRegex.find(block)?.groupValues?.get(1)?.trim()?.toDoubleOrNull() ?: continue
            if (sec < 0.0) continue
            val colorRaw = IqiyiColorRegex.find(block)?.groupValues?.get(1).orEmpty().trim()
            val colorHex = if (colorRaw.startsWith("#")) colorRaw else "#$colorRaw"
            val pos = IqiyiPosRegex.find(block)?.groupValues?.get(1)?.trim()?.toIntOrNull() ?: 0
            val mode = when (pos) {
                1 -> DanmakuMode.TOP
                2 -> DanmakuMode.BOTTOM
                else -> DanmakuMode.SCROLL
            }
            raw += DanmakuItem(
                timeMillis = (sec * 1000.0).toLong(),
                mode = mode,
                colorArgb = parseColorFlexible(colorHex),
                text = content.take(120),
            )
        }
        if (raw.size <= maxItems) return raw
        val sorted = raw.sortedBy { it.timeMillis }
        val step = sorted.size.toDouble() / maxItems.toDouble()
        val sampled = ArrayList<DanmakuItem>(maxItems)
        for (i in 0 until maxItems) {
            val idx = (i * step).toInt().coerceIn(0, sorted.lastIndex)
            sampled += sorted[idx]
        }
        return sampled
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

    private fun parseJson(jsonText: String, onDuration: (Long) -> Unit): List<DanmakuItem> {
        val out = ArrayList<DanmakuItem>(512)
        runCatching {
            if (jsonText.startsWith("[")) {
                parseArrayRows(JSONArray(jsonText), out)
                return out
            }
            val root = JSONObject(jsonText)
            onDuration(durationMillis(root.optDouble("videoDuration", 0.0)))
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

    internal fun parseColorFlexible(raw: String): Int {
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

    internal fun unescapeXml(value: String): String {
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
}

/**
 * 公开弹幕源聚合客户端：
 * - 内置三大免认证官方公开接口：哔哩哔哩（PGC/番剧/电影/UGC）、腾讯视频（MbSearch + dm.video.qq.com）、爱奇艺（homePageV3 + cmts.iqiyi.com）；
 * - 同时保留兼容弹弹play Open API v2 / 自建 danmu_api 代理、B站直链与 `.xml`/`.json` 直链拉取。
 */
internal object DanmakuSourceClient {
    private const val BrowserUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private val JsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val HtmlTagRegex = Regex("""<[^>]+>""")
    private val BiliBvRegex = Regex("""(BV[0-9A-Za-z]{10})""")
    private val BiliEpRegex = Regex("""(?:bilibili\.com/bangumi/play/|^)ep(\d+)""", RegexOption.IGNORE_CASE)
    private val BiliSsRegex = Regex("""(?:bilibili\.com/bangumi/play/|^)ss(\d+)""", RegexOption.IGNORE_CASE)
    private val IqiyiTvIdRegex = Regex("""tvid=(\d+)""", RegexOption.IGNORE_CASE)
    private val TencentStyleColorRegex = Regex(""""color"\s*:\s*"#?([0-9a-fA-F]{6})"""")
    private val TencentStylePosRegex = Regex(""""position"\s*:\s*(\d+)""")

    @Volatile private var cachedBiliCookie: String = ""
    @Volatile private var cachedBiliCookieAt: Long = 0L

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(MoyingHostsDns)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    internal sealed class BiliDirectTarget {
        data class Bvid(val bvid: String) : BiliDirectTarget()
        data class EpId(val epId: String) : BiliDirectTarget()
        data class SeasonId(val seasonId: String) : BiliDirectTarget()
    }

    fun normalizeBaseUrl(raw: String): String =
        raw.trim().trimEnd('/')

    fun cleanHtmlTags(raw: String): String =
        DanmakuParser.unescapeXml(HtmlTagRegex.replace(raw, "")).trim()

    fun extractEpisodeNumber(raw: String): Int? = DanmakuMatching.episodeNumber(raw)

    fun extractBilibiliDirectTarget(raw: String): BiliDirectTarget? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        BiliBvRegex.find(trimmed)?.let { return BiliDirectTarget.Bvid(it.groupValues[1]) }
        BiliEpRegex.find(trimmed)?.let { return BiliDirectTarget.EpId(it.groupValues[1]) }
        BiliSsRegex.find(trimmed)?.let { return BiliDirectTarget.SeasonId(it.groupValues[1]) }
        return null
    }

    fun isDirectDanmakuUrl(raw: String): Boolean {
        val trimmed = raw.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        if (extractBilibiliDirectTarget(trimmed) != null) return true
        return lower.endsWith(".xml") ||
            lower.endsWith(".json") ||
            lower.contains("/api/v2/comment/") ||
            lower.contains("comment.bilibili.com/") ||
            lower.contains("dm/list.so") ||
            lower.contains("format=xml") ||
            lower.contains("format=json")
    }

    internal fun rankCandidates(
        candidates: List<DanmakuEpisodeCandidate>, keyword: String, preferredEpisode: Int? = null,
    ) = DanmakuMatching.rank(candidates, DanmakuTarget(keyword, preferredEpisode))

    suspend fun searchEpisodes(
        preset: DanmakuSourcePreset,
        rawServerUrl: String,
        target: DanmakuTarget,
        includeCustom: Boolean,
    ): List<DanmakuEpisodeCandidate> = coroutineScope {
        val keyword = target.title.trim()
        if (keyword.isEmpty()) return@coroutineScope emptyList()
        val customOnly = preset == DanmakuSourcePreset.CUSTOM
        val auto = preset == DanmakuSourcePreset.AUTO
        val servers = when {
            customOnly -> DanmakuServers.addresses(rawServerUrl).also {
                require(it.isNotEmpty()) { "请先填写自定义弹幕源地址" }
            }
            auto && includeCustom -> runCatching { DanmakuServers.addresses(rawServerUrl) }.getOrDefault(emptyList())
            else -> emptyList()
        }
        val providers = mutableListOf<suspend () -> List<DanmakuEpisodeCandidate>>()
        if (auto || preset == DanmakuSourcePreset.BILIBILI) providers += { searchBilibili(keyword) }
        if (auto || preset == DanmakuSourcePreset.TENCENT) providers += { searchTencent(keyword) }
        if (auto || preset == DanmakuSourcePreset.IQIYI) providers += { searchIqiyi(keyword) }
        servers.forEachIndexed { index, server ->
            providers += { searchDanDanPlay(server, keyword).map { it.copy(sourceBadge = "自定义 ${index + 1}") } }
        }
        val gate = Semaphore(4)
        val results = providers.map { search ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    try { search() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
            }
        }.awaitAll()
        if (results.all { it == null }) throw IOException("弹幕源连接失败，请检查地址或稍后重试")
        DanmakuMatching.rank(results.filterNotNull().flatten(), target).take(240)
    }

    suspend fun fetchEpisodeComments(candidate: DanmakuEpisodeCandidate): DanmakuTrack =
        when (candidate.provider) {
            DanmakuProviderKind.BILIBILI_CID -> fetchBilibiliCid(candidate.episodeId, candidate.displayLabel)
            DanmakuProviderKind.BILIBILI_BVID -> fetchBilibiliBvid(candidate.episodeId, candidate.displayLabel)
            DanmakuProviderKind.TENCENT_VID -> fetchTencentVid(candidate.episodeId, candidate.displayLabel)
            DanmakuProviderKind.IQIYI_TVID -> fetchIqiyiTvId(candidate.episodeId, candidate.displayLabel)
            DanmakuProviderKind.DANDANPLAY -> fetchDanDanPlayComments(candidate)
        }

    fun fetchPlatformPage(rawServerUrl: String, rawPage: String): DanmakuTrack {
        val page = DanmakuServers.platformPage(rawPage) ?: throw IOException("请粘贴优酷或芒果 TV 的单集页面地址")
        val server = DanmakuServers.addresses(rawServerUrl).firstOrNull() ?: throw IOException("请先填写支持该平台的弹幕源")
        val url = "$server/api/v2/comment?url=" + URLEncoder.encode(page, "UTF-8") + "&format=json"
        val track = DanmakuParser.parseText(downloadText(url), "单集弹幕", "自定义 1")
        if (track.items.isEmpty()) throw IOException("该地址暂无弹幕，请确认第一个源支持此平台")
        return track
    }

    suspend fun fetchDirectUrl(rawUrl: String): DanmakuTrack {
        val trimmed = rawUrl.trim()
        extractBilibiliDirectTarget(trimmed)?.let { target ->
            return when (target) {
                is BiliDirectTarget.Bvid -> fetchBilibiliBvid(target.bvid, "B站 ${target.bvid}")
                is BiliDirectTarget.EpId -> {
                    val epIdNum = target.epId.toLongOrNull() ?: 0L
                    val body = downloadText(
                        "https://api.bilibili.com/pgc/view/web/season?ep_id=${target.epId}",
                        headers = mapOf("Referer" to "https://www.bilibili.com/"),
                    )
                    val result = JSONObject(body).optJSONObject("result")
                    val title = result?.optString("title").orEmpty().ifBlank { "B站剧集" }
                    val episodes = result?.optJSONArray("episodes")
                    var matchedCid = 0L
                    var epName = "ep${target.epId}"
                    if (episodes != null) {
                        for (i in 0 until episodes.length()) {
                            val ep = episodes.optJSONObject(i) ?: continue
                            if (ep.optLong("id") == epIdNum || matchedCid == 0L) {
                                matchedCid = ep.optLong("cid")
                                epName = ep.optString("title").ifBlank { epName }
                                if (ep.optLong("id") == epIdNum) break
                            }
                        }
                    }
                    if (matchedCid <= 0L) throw IOException("未找到该 B 站剧集的弹幕 ID")
                    fetchBilibiliCid(matchedCid.toString(), "$title · $epName")
                }
                is BiliDirectTarget.SeasonId -> {
                    val body = downloadText(
                        "https://api.bilibili.com/pgc/view/web/season?season_id=${target.seasonId}",
                        headers = mapOf("Referer" to "https://www.bilibili.com/"),
                    )
                    val result = JSONObject(body).optJSONObject("result")
                    val title = result?.optString("title").orEmpty().ifBlank { "B站剧集" }
                    val firstEp = result?.optJSONArray("episodes")?.optJSONObject(0)
                    val cid = firstEp?.optLong("cid") ?: 0L
                    if (cid <= 0L) throw IOException("未找到该 B 站番剧的弹幕 ID")
                    fetchBilibiliCid(cid.toString(), "$title · ${firstEp?.optString("title").orEmpty().ifBlank { "第 1 集" }}")
                }
            }
        }
        if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
            throw IllegalArgumentException("请输入 http(s):// 弹幕地址或 B站 BV/ep/ss 链接")
        }
        val body = downloadText(trimmed)
        val track = DanmakuParser.parseText(body, trimmed.substringAfterLast('/').ifBlank { "网络弹幕" }, "直链弹幕")
        if (track.items.isEmpty()) throw IOException("未从该地址解析到有效弹幕")
        return track
    }

    // --- 1. 哔哩哔哩官方公开弹幕 ---

    private fun ensureBiliCookie(): String {
        val now = System.currentTimeMillis()
        if (cachedBiliCookie.isNotEmpty() && now - cachedBiliCookieAt < 25 * 60_000L) return cachedBiliCookie
        val fetched = runCatching {
            val req = Request.Builder()
                .url("https://www.bilibili.com/")
                .header("User-Agent", BrowserUa)
                .build()
            http.newCall(req).execute().use { resp ->
                resp.headers("Set-Cookie")
                    .map { it.substringBefore(';').trim() }
                    .filter { it.startsWith("buvid3=") || it.startsWith("b_nut=") }
                    .joinToString("; ")
            }
        }.getOrDefault("")
        val resolved = fetched.ifBlank { "buvid3=${UUID.randomUUID().toString().uppercase(Locale.ROOT)}infoc" }
        cachedBiliCookie = resolved
        cachedBiliCookieAt = now
        return resolved
    }

    private suspend fun searchBilibili(keyword: String): List<DanmakuEpisodeCandidate> = coroutineScope {
        val cookie = ensureBiliCookie()
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        val headers = mapOf("Cookie" to cookie, "Referer" to "https://www.bilibili.com/")

        val bangumiTask = async {
            runCatching {
                downloadText("https://api.bilibili.com/x/web-interface/search/type?search_type=media_bangumi&keyword=$encoded", headers)
            }.getOrNull()
        }
        val ftTask = async {
            runCatching {
                downloadText("https://api.bilibili.com/x/web-interface/search/type?search_type=media_ft&keyword=$encoded", headers)
            }.getOrNull()
        }

        val seasonPairs = ArrayList<Pair<Long, String>>()
        for (raw in listOfNotNull(bangumiTask.await(), ftTask.await())) {
            val resultArr = runCatching { JSONObject(raw).optJSONObject("data")?.optJSONArray("result") }.getOrNull() ?: continue
            for (i in 0 until minOf(resultArr.length(), 3)) {
                val item = resultArr.optJSONObject(i) ?: continue
                val sid = item.optLong("season_id", 0L)
                val title = cleanHtmlTags(item.optString("title"))
                if (sid > 0L && title.isNotBlank() && seasonPairs.none { it.first == sid }) {
                    seasonPairs += sid to title
                }
            }
        }

        val out = ArrayList<DanmakuEpisodeCandidate>()
        if (seasonPairs.isNotEmpty()) {
            val seasonDetails = seasonPairs.take(3).map { (sid, fallbackTitle) ->
                async {
                    runCatching {
                        val body = downloadText(
                            "https://api.bilibili.com/pgc/view/web/season?season_id=$sid",
                            mapOf("Referer" to "https://www.bilibili.com/"),
                        )
                        val result = JSONObject(body).optJSONObject("result") ?: return@runCatching emptyList<DanmakuEpisodeCandidate>()
                        val title = cleanHtmlTags(result.optString("title").ifBlank { fallbackTitle })
                        val episodes = result.optJSONArray("episodes") ?: return@runCatching emptyList<DanmakuEpisodeCandidate>()
                        val list = ArrayList<DanmakuEpisodeCandidate>(episodes.length())
                        for (i in 0 until episodes.length()) {
                            val ep = episodes.optJSONObject(i) ?: continue
                            val cid = ep.optLong("cid", 0L)
                            if (cid <= 0L) continue
                            val badge = ep.optString("badge")
                            val rawTitle = ep.optString("title").trim()
                            val longTitle = ep.optString("long_title").trim()
                            if (badge.contains("预告") || rawTitle.contains("预告") || rawTitle.startsWith("PV", true)) continue
                            val epNum = extractEpisodeNumber(rawTitle)
                            val epLabel = when {
                                epNum != null && longTitle.isNotBlank() -> "第 $epNum 集 · $longTitle"
                                epNum != null -> "第 $epNum 集"
                                rawTitle.isNotBlank() -> rawTitle
                                longTitle.isNotBlank() -> longTitle
                                else -> "正片"
                            }
                            list += DanmakuEpisodeCandidate(
                                episodeId = cid.toString(),
                                animeTitle = title,
                                episodeTitle = epLabel,
                                provider = DanmakuProviderKind.BILIBILI_CID,
                                sourceBadge = "B站",
                                episodeNumber = epNum ?: if (episodes.length() == 1) 1 else null,
                                durationMs = ep.optLong("duration", 0L).coerceAtLeast(0L),
                            )
                        }
                        list
                    }.getOrDefault(emptyList())
                }
            }.awaitAll()
            seasonDetails.forEach(out::addAll)
        }

        // 若 PGC 番剧/影视无结果，兜底检索普通投稿视频（常见于冷门老电影或 UP 主搬运解说）。
        if (out.isEmpty()) {
            val videoRaw = runCatching {
                downloadText("https://api.bilibili.com/x/web-interface/search/type?search_type=video&keyword=$encoded", headers)
            }.getOrNull()
            val arr = runCatching { JSONObject(videoRaw.orEmpty()).optJSONObject("data")?.optJSONArray("result") }.getOrNull()
            if (arr != null) {
                for (i in 0 until minOf(arr.length(), 8)) {
                    val v = arr.optJSONObject(i) ?: continue
                    val bvid = v.optString("bvid").trim()
                    val title = cleanHtmlTags(v.optString("title"))
                    val duration = v.optString("duration").trim()
                    if (bvid.isNotEmpty() && title.isNotEmpty()) {
                        out += DanmakuEpisodeCandidate(
                            episodeId = bvid,
                            animeTitle = title,
                            episodeTitle = if (duration.isNotBlank()) "投稿 · $duration" else "投稿视频",
                            provider = DanmakuProviderKind.BILIBILI_BVID,
                            sourceBadge = "B站投稿",
                            durationMs = duration.split(':').mapNotNull { it.toLongOrNull() }
                                .fold(0L) { time, part -> time * 60 + part } * 1000L,
                        )
                    }
                }
            }
        }
        out
    }

    private fun fetchBilibiliBvid(bvid: String, label: String): DanmakuTrack {
        val body = downloadText(
            "https://api.bilibili.com/x/web-interface/view?bvid=$bvid",
            headers = mapOf("Referer" to "https://www.bilibili.com/"),
        )
        val cid = JSONObject(body).optJSONObject("data")?.optLong("cid", 0L) ?: 0L
        if (cid <= 0L) throw IOException("无法获取该 B 站视频的弹幕 ID")
        return fetchBilibiliCid(cid.toString(), label)
    }

    private fun fetchBilibiliCid(cid: String, label: String): DanmakuTrack {
        val xml = runCatching {
            downloadText("https://comment.bilibili.com/$cid.xml", headers = mapOf("Referer" to "https://www.bilibili.com/"))
        }.getOrElse {
            downloadText("https://api.bilibili.com/x/v1/dm/list.so?oid=$cid", headers = mapOf("Referer" to "https://www.bilibili.com/"))
        }
        val track = DanmakuParser.parseText(xml, label, "哔哩哔哩")
        if (track.items.isEmpty()) throw IOException("B 站该视频暂无公开弹幕")
        return track
    }

    // --- 2. 腾讯视频官方公开弹幕 ---

    private fun searchTencent(keyword: String): List<DanmakuEpisodeCandidate> {
        val payload = JSONObject().apply {
            put("version", "25042201")
            put("clientType", 1)
            put("filterValue", "")
            put("uuid", UUID.randomUUID().toString())
            put("retry", 0)
            put("query", keyword)
            put("pagenum", 0)
            put("isPrefetch", true)
            put("pagesize", 8)
            put("queryFrom", 0)
            put("searchDatakey", "")
            put("transInfo", "")
            put("isneedQc", true)
            put("preQid", "")
            put("adClientInfo", "")
            put("extraInfo", JSONObject().put("isNewMarkLabel", "1").put("multi_terminal_pc", "1"))
        }
        val req = Request.Builder()
            .url("https://pbaccess.video.qq.com/trpc.videosearch.mobile_search.MultiTerminalSearch/MbSearch?vplatform=2")
            .post(payload.toString().toRequestBody(JsonMediaType))
            .header("User-Agent", BrowserUa)
            .header("Origin", "https://v.qq.com")
            .header("Referer", "https://v.qq.com/")
            .build()
        val body = executeText(req)
        val itemList = JSONObject(body)
            .optJSONObject("data")
            ?.optJSONObject("normalList")
            ?.optJSONArray("itemList") ?: return emptyList()

        val out = ArrayList<DanmakuEpisodeCandidate>()
        for (i in 0 until minOf(itemList.length(), 8)) {
            val item = itemList.optJSONObject(i) ?: continue
            val info = item.optJSONObject("videoInfo") ?: continue
            val title = cleanHtmlTags(info.optString("title"))
            if (title.isBlank()) continue
            val isMovie = info.optString("typeName").contains("电影")

            fun collectFromSites(sites: JSONArray?): Int {
                if (sites == null || sites.length() == 0) return 0
                var added = 0
                // 优先取腾讯视频本站站点
                val orderedIndices = (0 until sites.length()).sortedByDescending { idx ->
                    val s = sites.optJSONObject(idx)
                    if (s?.optString("enName") == "qq" || s?.optString("showName")?.contains("腾讯") == true) 1 else 0
                }
                for (idx in orderedIndices) {
                    val site = sites.optJSONObject(idx) ?: continue
                    val eps = site.optJSONArray("episodeInfoList") ?: continue
                    if (eps.length() == 0) continue
                    for (j in 0 until eps.length()) {
                        val ep = eps.optJSONObject(j) ?: continue
                        val vid = ep.optString("id").trim()
                        if (vid.isEmpty()) continue
                        val rawEpTitle = ep.optString("title").trim()
                        val durationSec = ep.optString("duration").toIntOrNull() ?: 0
                        if (rawEpTitle.contains("预告") || rawEpTitle.contains("片花") || rawEpTitle.contains("花絮")) continue
                        if (isMovie && durationSec in 1..600) continue
                        val epNum = extractEpisodeNumber(rawEpTitle)
                        val epLabel = when {
                            rawEpTitle == "立即播放" || rawEpTitle.isBlank() -> "正片"
                            epNum != null && rawEpTitle == epNum.toString() -> "第 $epNum 集"
                            else -> rawEpTitle
                        }
                        out += DanmakuEpisodeCandidate(
                            episodeId = vid,
                            animeTitle = title,
                            episodeTitle = epLabel,
                            provider = DanmakuProviderKind.TENCENT_VID,
                            sourceBadge = "腾讯",
                            episodeNumber = epNum ?: if (isMovie) 1 else null,
                            durationMs = durationSec.coerceAtLeast(0) * 1000L,
                        )
                        added++
                    }
                    if (added > 0) break
                }
                return added
            }

            if (collectFromSites(info.optJSONArray("episodeSites")) == 0) {
                collectFromSites(info.optJSONArray("playSites"))
            }
        }
        return out
    }

    private suspend fun fetchTencentVid(vid: String, label: String): DanmakuTrack = coroutineScope {
        val baseBody = downloadText("https://dm.video.qq.com/barrage/base/$vid", mapOf("Referer" to "https://v.qq.com/"))
        val segIndex = JSONObject(baseBody).optJSONObject("segment_index")
            ?: throw IOException("腾讯视频该剧集暂无公开弹幕")
        val segments = ArrayList<Pair<Long, String>>()
        val keys = segIndex.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val entry = segIndex.optJSONObject(k) ?: continue
            val name = entry.optString("segment_name").trim()
            val start = entry.optString("segment_start", k).toLongOrNull() ?: k.toLongOrNull() ?: 0L
            if (name.isNotEmpty()) segments += start to name
        }
        if (segments.isEmpty()) throw IOException("腾讯视频该剧集暂无公开弹幕")
        segments.sortBy { it.first }

        // 常规剧集（<= 120 段即 60 分钟内）全段连续拉取；超长电影均匀采样 120 段，兼顾覆盖率与省流量。
        val maxSegments = 120
        val selectedSegments = if (segments.size <= maxSegments) {
            segments
        } else {
            val step = segments.size.toDouble() / maxSegments.toDouble()
            List(maxSegments) { idx -> segments[(idx * step).toInt().coerceIn(0, segments.lastIndex)] }
        }

        val gate = Semaphore(6)
        val perSegmentCap = if (selectedSegments.size > 60) 32 else 45
        val chunks = selectedSegments.map { (_, segName) ->
            async {
                gate.withPermit {
                    runCatching {
                        val segText = downloadText(
                            "https://dm.video.qq.com/barrage/segment/$vid/$segName",
                            mapOf("Referer" to "https://v.qq.com/"),
                        )
                        parseTencentSegment(segText, perSegmentCap)
                    }.getOrDefault(emptyList())
                }
            }
        }.awaitAll()

        val items = chunks.flatten().sortedBy { it.timeMillis }
        if (items.isEmpty()) throw IOException("腾讯视频该剧集暂无公开弹幕")
        DanmakuTrack(title = label, sourceLabel = "腾讯视频", items = items)
    }

    private fun parseTencentSegment(jsonText: String, maxPerSegment: Int): List<DanmakuItem> {
        val list = JSONObject(jsonText).optJSONArray("barrage_list") ?: return emptyList()
        val scored = ArrayList<Pair<Double, DanmakuItem>>(list.length())
        for (i in 0 until list.length()) {
            val obj = list.optJSONObject(i) ?: continue
            val content = obj.optString("content").replace('\n', ' ').trim()
            if (content.isEmpty()) continue
            val offsetMs = obj.optString("time_offset").toLongOrNull() ?: obj.optLong("time_offset", -1L)
            if (offsetMs < 0L) continue
            val styleRaw = obj.optString("content_style")
            val colorHex = TencentStyleColorRegex.find(styleRaw)?.groupValues?.get(1)
            val colorArgb = if (colorHex != null) DanmakuParser.parseColorFlexible("#$colorHex") else 0xFFFFFFFF.toInt()
            val pos = TencentStylePosRegex.find(styleRaw)?.groupValues?.get(1)?.toIntOrNull() ?: 1
            val mode = when (pos) {
                2 -> DanmakuMode.TOP
                3 -> DanmakuMode.BOTTOM
                else -> DanmakuMode.SCROLL
            }
            val weight = obj.optDouble("content_score", 0.0) + (obj.optString("up_count").toDoubleOrNull() ?: 0.0) * 10.0
            scored += weight to DanmakuItem(
                timeMillis = offsetMs,
                mode = mode,
                colorArgb = colorArgb,
                text = content.take(120),
            )
        }
        return if (scored.size <= maxPerSegment) {
            scored.map { it.second }
        } else {
            scored.sortedByDescending { it.first }.take(maxPerSegment).map { it.second }
        }
    }

    // --- 3. 爱奇艺官方公开弹幕 ---

    private fun searchIqiyi(keyword: String): List<DanmakuEpisodeCandidate> {
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        val body = downloadText(
            "https://mesh.if.iqiyi.com/portal/lw/search/homePageV3?key=$encoded&pageNum=1&pageSize=8",
            headers = mapOf("Referer" to "https://www.iqiyi.com/"),
        )
        val templates = JSONObject(body).optJSONObject("data")?.optJSONArray("templates") ?: return emptyList()
        val out = ArrayList<DanmakuEpisodeCandidate>()
        for (i in 0 until templates.length()) {
            val tmpl = templates.optJSONObject(i) ?: continue
            val templateCode = tmpl.optInt("template", 0)
            // 101/102/103/104 为正片专辑模板，跳过 108 等短片解说聚合条目
            if (templateCode !in setOf(101, 102, 103, 104)) continue
            val album = tmpl.optJSONObject("albumInfo") ?: continue
            val albumTitle = cleanHtmlTags(album.optString("title"))
            if (albumTitle.isBlank()) continue
            val videos = album.optJSONArray("videos")
            if (videos != null && videos.length() > 0) {
                for (j in 0 until videos.length()) {
                    val v = videos.optJSONObject(j) ?: continue
                    val qipuId = v.optLong("qipuId", 0L).takeIf { it > 0L }?.toString()
                        ?: v.optString("qipuId").trim()
                    if (qipuId.length < 4) continue
                    val numStr = v.optString("number").trim()
                    val videoTitle = v.optString("title")
                    if (videoTitle.contains("预告") || videoTitle.contains("花絮") || videoTitle.contains("彩蛋")) continue
                    val epNum = numStr.toIntOrNull() ?: extractEpisodeNumber(videoTitle)
                    val epLabel = when {
                        epNum != null -> "第 $epNum 集"
                        v.optString("title").isNotBlank() -> cleanHtmlTags(v.optString("title"))
                        else -> "正片"
                    }
                    out += DanmakuEpisodeCandidate(
                        episodeId = qipuId,
                        animeTitle = albumTitle,
                        episodeTitle = epLabel,
                        provider = DanmakuProviderKind.IQIYI_TVID,
                        sourceBadge = "爱奇艺",
                        episodeNumber = epNum,
                    )
                }
            } else {
                val playUrl = album.optString("playUrl")
                val tvId = IqiyiTvIdRegex.find(playUrl)?.groupValues?.get(1)
                    ?: album.optLong("qipuId", 0L).takeIf { it > 0L }?.toString()
                    ?: continue
                if (tvId.length < 4) continue
                out += DanmakuEpisodeCandidate(
                    episodeId = tvId,
                    animeTitle = albumTitle,
                    episodeTitle = "正片",
                    provider = DanmakuProviderKind.IQIYI_TVID,
                    sourceBadge = "爱奇艺",
                    episodeNumber = 1,
                )
            }
        }
        return out
    }

    private suspend fun fetchIqiyiTvId(tvId: String, label: String): DanmakuTrack = coroutineScope {
        if (tvId.length < 4) throw IOException("爱奇艺剧集 ID 无效")
        val a = tvId.substring(tvId.length - 4, tvId.length - 2)
        val b = tvId.substring(tvId.length - 2)
        val collected = ArrayList<DanmakuItem>(2048)
        val batchSize = 5
        val maxParts = 30 // 30 * 5 min = 150 min
        var part = 1
        while (part <= maxParts) {
            val end = minOf(part + batchSize - 1, maxParts)
            val batch = (part..end).map { idx ->
                async {
                    val url = "https://cmts.iqiyi.com/bullet/$a/$b/${tvId}_300_${idx}.z"
                    runCatching {
                        val xml = downloadText(url, headers = mapOf("Referer" to "https://www.iqiyi.com/"))
                        DanmakuParser.parseIqiyiBulletXml(xml, maxItems = 260)
                    }.getOrNull()
                }
            }.awaitAll()
            var anyMissing = false
            for (chunk in batch) {
                if (chunk == null) {
                    anyMissing = true
                } else {
                    collected.addAll(chunk)
                }
            }
            if (anyMissing) break
            part = end + 1
        }
        if (collected.isEmpty()) throw IOException("爱奇艺该剧集暂无公开弹幕")
        DanmakuTrack(title = label, sourceLabel = "爱奇艺", items = collected.sortedBy { it.timeMillis })
    }

    // --- 4. 自定义弹弹play v2 / danmu_api 兼容源 ---

    fun searchDanDanPlay(rawServerUrl: String, keyword: String): List<DanmakuEpisodeCandidate> {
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
                    results += DanmakuEpisodeCandidate(
                        episodeId = epId,
                        animeTitle = animeTitle,
                        episodeTitle = epTitle.ifBlank { "正片" },
                        provider = DanmakuProviderKind.DANDANPLAY,
                        sourceBadge = "自定义",
                        episodeNumber = extractEpisodeNumber(epTitle),
                        server = base,
                        durationMs = durationMillis(ep.optDouble("duration", 0.0)),
                    )
                }
            }
        }
        return results
    }

    private fun fetchDanDanPlayComments(candidate: DanmakuEpisodeCandidate): DanmakuTrack {
        val base = candidate.server
        if (base.isEmpty()) throw IOException("请重新搜索此弹幕源")
        val id = URLEncoder.encode(candidate.episodeId, "UTF-8").replace("+", "%20")
        val url = "$base/api/v2/comment/$id?withRelated=true&format=json&duration=true"
        val track = DanmakuParser.parseText(downloadText(url), candidate.displayLabel, candidate.sourceBadge)
        if (track.items.isEmpty()) throw IOException("该剧集暂无可用弹幕")
        return track
    }

    private fun downloadText(url: String, headers: Map<String, String> = emptyMap()): String {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "application/json, application/xml, text/xml, */*")
            .header("User-Agent", BrowserUa)
        headers.forEach { (k, v) -> builder.header(k, v) }
        return executeText(builder.build())
    }

    private fun executeText(req: Request): String {
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("弹幕接口返回 HTTP ${resp.code}")
            val stream = resp.body?.byteStream() ?: throw IOException("弹幕响应为空")
            val bytes = DanmakuParser.readBounded(stream)
            val plain = DanmakuParser.decompressBytes(bytes, resp.header("Content-Encoding"))
            return SubtitleParser.decodeBytes(plain)
        }
    }
}

/** 纯 Kotlin 弹幕播放时钟与稳定轨道分配器（100% JVM 可单测）：避免倍速抖动与飞行中途跳行。 */
internal object DanmakuPlaybackClock {
    fun advancePosition(anchorPosMillis: Long, elapsedWallMillis: Long, playbackSpeed: Float): Long {
        val safeElapsed = elapsedWallMillis.coerceIn(0L, 1_200L)
        val safeSpeed = playbackSpeed.takeIf { it.isFinite() }?.coerceIn(0.25f, 4f) ?: 1f
        return anchorPosMillis + (safeElapsed * safeSpeed).toLong()
    }
}

internal class DanmakuLaneState {
    private val assignedLanes = LinkedHashMap<Long, Int>(64, 0.75f, true)

    fun clear() = assignedLanes.clear()

    fun assignScrollLane(
        itemKey: Long,
        preferredLane: Int,
        laneCount: Int,
        itemLeftX: Float,
        laneRightEdges: FloatArray,
    ): Int {
        val safeCount = laneCount.coerceAtLeast(1)
        val existing = assignedLanes[itemKey]
        if (existing != null && existing in 0 until safeCount) {
            return existing
        }
        val start = ((preferredLane % safeCount) + safeCount) % safeCount
        var chosen = -1
        for (offset in 0 until safeCount) {
            val candidate = (start + offset) % safeCount
            if (laneRightEdges[candidate] <= itemLeftX) {
                chosen = candidate
                break
            }
        }
        if (chosen >= 0) {
            assignedLanes[itemKey] = chosen
            if (assignedLanes.size > 240) {
                val oldest = assignedLanes.entries.iterator().next().key
                assignedLanes.remove(oldest)
            }
        }
        return chosen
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
    playbackSpeed: Float = 1f,
    hasSubtitle: Boolean = false,
) {
    if (track == null || !config.enabled || track.items.isEmpty()) return
    val reducedMotion = LocalReducedMotion.current
    val density = LocalDensity.current
    val scrollDurationMs = (8_500L / config.speedMultiplier).toLong().coerceIn(3_500L, 14_000L)
    val blockWords = remember(config.blockKeywords) { config.parsedBlockWords }

    // 在 500ms 播放器轮询之间按实际倍速平滑插值毫秒时间，杜绝倍速播放时的弹幕折返抖动。
    var anchorPos by remember(track) { mutableLongStateOf(positionMillis) }
    var anchorFrameNs by remember(track) { mutableLongStateOf(System.nanoTime()) }
    var renderTimeMillis by remember(track) { mutableLongStateOf(positionMillis) }
    val latestSpeed by rememberUpdatedState(playbackSpeed)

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
                val elapsedMs = (frameNs - anchorFrameNs) / 1_000_000L
                renderTimeMillis = DanmakuPlaybackClock.advancePosition(anchorPos, elapsedMs, latestSpeed)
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

    val textSizePx = with(density) { config.fontSizeSp.sp.toPx() }
    val strokePx = with(density) { 2.2.dp.toPx() }
    val rowPaddingPx = with(density) { 6.dp.toPx() }
    val topMarginPx = with(density) { 10.dp.toPx() }
    val subtitleReservePx = with(density) { if (hasSubtitle) 64.dp.toPx() else 12.dp.toPx() }

    val layout = remember(track, scrollDurationMs, config.showTopBottom, blockWords, config.maxVisible, textSizePx) {
        DanmakuLayout(track.items, scrollDurationMs, config.showTopBottom, blockWords, config.maxVisible) { item ->
            fillPaint.textSize = textSizePx * item.fontScale
            fillPaint.measureText(item.text)
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        val lineHeight = textSizePx + rowPaddingPx
        val usableHeight = (size.height * config.displayAreaFraction).coerceAtLeast(lineHeight)
        val laneCount = (usableHeight / lineHeight).toInt().coerceIn(2, 16)
        val alphaInt = (config.opacity * 255f).toInt().coerceIn(32, 255)
        strokePaint.color = (config.opacity * 220f).toInt().coerceIn(28, 220) shl 24
        strokePaint.strokeWidth = strokePx

        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            val adjustedTime = (renderTimeMillis + config.offsetMillis).coerceAtLeast(0L)
            layout.forEachVisible(adjustedTime, size.width, laneCount) { item, lane, x ->
                val baselineY = if (item.mode == DanmakuMode.BOTTOM) {
                    val bottom = size.height - subtitleReservePx - lane * lineHeight - rowPaddingPx
                    if (bottom < lineHeight) return@forEachVisible
                    bottom
                } else {
                    topMarginPx + (lane + 1) * lineHeight - rowPaddingPx * 0.5f
                }
                val scaledTextPx = textSizePx * item.fontScale
                fillPaint.textSize = scaledTextPx
                strokePaint.textSize = scaledTextPx
                fillPaint.color = (item.colorArgb and 0x00FFFFFF) or (alphaInt shl 24)
                native.drawText(item.text, x, baselineY, strokePaint)
                native.drawText(item.text, x, baselineY, fillPaint)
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
    onSearch: (DanmakuSourcePreset, String, String, Boolean) -> Unit,
    onLoadDirectUrl: (String) -> Unit,
    onLoadPlatformPage: (String, String) -> Unit,
    onSelectCandidate: (DanmakuEpisodeCandidate) -> Unit,
    onResetSearch: () -> Unit,
) {
    var activeTab by remember { mutableStateOf(DanmakuPanelTab.SOURCE) }
    var serverDraft by remember(config.serverUrl) { mutableStateOf(config.serverUrl) }
    var keywordDraft by remember(movieTitle) { mutableStateOf(movieTitle) }
    var blockDraft by remember(config.blockKeywords) { mutableStateOf(config.blockKeywords) }
    val preset = config.sourcePreset
    val custom = preset == DanmakuSourcePreset.CUSTOM
    val servers = (if (custom) serverDraft else config.serverUrl).trim()
    val isCustomDirect = custom && DanmakuServers.direct(servers)
    val validated = remember(servers) { runCatching { DanmakuServers.addresses(servers) } }
    val sourceError = validated.exceptionOrNull()?.message
    val serverCount = validated.getOrNull()?.size ?: 0
    val looksLikeUrl = "://" in keywordDraft
    val platformPage = if (custom && looksLikeUrl) DanmakuServers.platformPage(keywordDraft) else null
    fun saveServers(include: Boolean = config.includeCustomInAuto) {
        onConfigChange(config.copy(serverUrl = servers, includeCustomInAuto = serverCount > 0 && include))
    }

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
            Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            when (activeTab) {
                DanmakuPanelTab.SOURCE -> {
                    MoyingSwitch(
                        label = "显示弹幕",
                        subtitle = if (track != null) "已加载「${track.title}」· ${track.items.size} 条（${track.sourceLabel}）" else "已内置公开弹幕源，点击一键匹配即可载入",
                        checked = config.enabled,
                        onCheckedChange = { onConfigChange(config.copy(enabled = it)) },
                        horizontalPadding = Theme.Space.None,
                        verticalPadding = Theme.Space.XSmall,
                    )

                    AppText("弹幕源选择", style = Theme.Type.Label)
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    ) {
                        DanmakuSourcePreset.entries.forEach { option ->
                            PlayerChip(
                                text = option.label,
                                selected = preset == option,
                                onClick = { onResetSearch(); onConfigChange(config.copy(sourcePreset = option)) },
                            )
                        }
                    }
                    AppText(preset.subtitle, style = Theme.Type.Micro, color = Theme.Colors.Secondary)

                    if (custom) {
                        DanmakuTextField(
                            value = serverDraft,
                            placeholder = "每行一个服务地址，或单独粘贴 B 站 / XML / JSON 链接",
                            lines = 4,
                            onValueChange = { serverDraft = it; onResetSearch() },
                        )
                        if (!isCustomDirect) {
                            AppText(
                                sourceError ?: "每行一个地址，最多 6 个。支持的平台取决于服务端。下方可填片名或优酷、芒果 TV 单集网址。",
                                style = Theme.Type.Micro, color = if (sourceError == null) Theme.Colors.Secondary else Theme.Colors.Accent,
                            )
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                AppText(
                                    if (config.serverUrl == serverDraft.trim()) "已保存 $serverCount 个源" else "地址有改动",
                                    style = Theme.Type.Caption, modifier = Modifier.weight(1f),
                                )
                                PlayerChip("保存地址", { saveServers() }, enabled = sourceError == null && !searching)
                            }
                        }
                    }
                    if ((preset == DanmakuSourcePreset.AUTO || custom) && !isCustomDirect && serverCount > 0) {
                        MoyingSwitch(
                            label = "加入全网搜索",
                            subtitle = "全网搜索时也向这 $serverCount 个自定义源发送片名",
                            checked = config.includeCustomInAuto,
                            onCheckedChange = { saveServers(it); onResetSearch() },
                            horizontalPadding = Theme.Space.None, verticalPadding = Theme.Space.XSmall,
                        )
                    }
                    if (!isCustomDirect) {
                        DanmakuTextField(
                            value = keywordDraft,
                            placeholder = if (custom) "片名或优酷、芒果 TV 单集网址" else "输入片名搜索公开弹幕",
                            onValueChange = { keywordDraft = it; onResetSearch() },
                        )
                        if (platformPage != null) {
                            AppText("只将单集页面发给第一个自定义源", style = Theme.Type.Micro, color = Theme.Colors.Secondary)
                        } else if (looksLikeUrl) {
                            AppText("请填写片名，或在自定义源下粘贴优酷、芒果 TV 单集网址", style = Theme.Type.Micro)
                        }
                    }
                    val canQuery = !searching && (!custom || serverCount > 0) && keywordDraft.isNotBlank() && !looksLikeUrl
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        if (isCustomDirect) {
                            ActionButton(
                                label = if (searching) "加载中…" else "拉取直链弹幕",
                                onClick = { onLoadDirectUrl(serverDraft.trim()) },
                                modifier = Modifier.weight(1f),
                                enabled = !searching,
                            )
                        } else if (platformPage != null) {
                            ActionButton(
                                label = if (searching) "加载中…" else "加载单集弹幕",
                                onClick = { saveServers(); onLoadPlatformPage(serverDraft, platformPage) },
                                modifier = Modifier.weight(1f), enabled = !searching && serverCount > 0,
                            )
                        } else {
                            ActionButton(
                                label = if (searching) "匹配中…" else "一键匹配本集",
                                onClick = { if (custom) saveServers(); onSearch(preset, servers, keywordDraft, true) },
                                modifier = Modifier.weight(1f), enabled = canQuery,
                            )
                            ActionButton(
                                label = "手动选集",
                                onClick = { if (custom) saveServers(); onSearch(preset, servers, keywordDraft, false) },
                                modifier = Modifier.weight(0.75f), enabled = canQuery, primary = false,
                            )
                        }
                    }
                    if (searching) {
                        PlayerChip("取消查找", onResetSearch, modifier = Modifier.fillMaxWidth())
                    }

                    if (!notice.isNullOrBlank()) {
                        AppText(notice, style = Theme.Type.Caption, color = Theme.Colors.Accent)
                    }

                    if (candidates.isNotEmpty()) {
                        val onMedia = LocalVideoBackdrop.current != null
                        val cardFill = if (onMedia) VideoOverlayTokens.CardSurface else Theme.Glass.FieldFill
                        val titleColor = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
                        val subColor = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
                        var page by remember(candidates) { mutableIntStateOf(0) }
                        val pages = (candidates.size + 11) / 12
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            AppText("${candidates.size} 个结果 · ${page + 1}/$pages", style = Theme.Type.Micro,
                                modifier = Modifier.weight(1f), color = subColor)
                            if (pages > 1) {
                                PlayerChip("上一页", { page-- }, enabled = page > 0)
                                PlayerChip("下一页", { page++ }, enabled = page + 1 < pages)
                            }
                        }
                        candidates.drop(page * 12).take(12).forEach { cand ->
                            Column(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(Theme.Radius.Control))
                                    .background(cardFill)
                                    .hapticClickable(enabled = !searching) { onSelectCandidate(cand) }
                                    .padding(Theme.Space.Small),
                            ) {
                                AppText(cand.episodeTitle, style = Theme.Type.Label, maxLines = 2,
                                    color = if (track?.title == cand.displayLabel) Theme.Colors.Accent else titleColor)
                                AppText("${cand.sourceBadge} · ${cand.animeTitle}", style = Theme.Type.Micro,
                                    color = subColor, maxLines = 2)
                            }
                        }
                    }

                    SettingsDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        ActionButton("导入本地弹幕", onImportLocal, Modifier.weight(1f), primary = false)
                        if (track != null) {
                            ActionButton("清空", onClearTrack, Modifier.weight(0.55f), primary = false)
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
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            AppText("时间偏移（适配不同片头剪辑）", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                            PlayerChip(
                                String.format(Locale.ROOT, "%+.1fs（归零）", config.offsetMillis / 1000f),
                                { onConfigChange(config.copy(offsetMillis = 0L)) },
                                selected = config.offsetMillis != 0L,
                            )
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                        ) {
                            listOf(-2_000L to "-2s", -500L to "-0.5s", 500L to "+0.5s", 2_000L to "+2s").forEach { (delta, label) ->
                                PlayerChip(
                                    label,
                                    {
                                        val next = (config.offsetMillis + delta)
                                            .coerceIn(-DanmakuConfig.MaxAbsOffsetMillis, DanmakuConfig.MaxAbsOffsetMillis)
                                        onConfigChange(config.copy(offsetMillis = next))
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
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
    lines: Int = 1,
    onValueChange: (String) -> Unit,
) {
    val onMedia = LocalVideoBackdrop.current != null
    val inputShape = RoundedCornerShape(Theme.Radius.Control)
    val fill = if (onMedia) VideoOverlayTokens.FieldFill else Theme.Glass.FieldFill
    val borderColor = if (onMedia) VideoOverlayTokens.FieldBorder else Theme.Colors.Border
    val textColor = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
    val placeholderColor = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Muted
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 40.dp)
            .clip(inputShape)
            .background(fill)
            .border(Theme.Space.Hairline, borderColor, inputShape)
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            AppText(placeholder, style = Theme.Type.Caption, color = placeholderColor, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = lines == 1,
            maxLines = lines,
            textStyle = Theme.Type.Caption.copy(color = textColor),
            cursorBrush = SolidColor(Theme.Colors.Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
