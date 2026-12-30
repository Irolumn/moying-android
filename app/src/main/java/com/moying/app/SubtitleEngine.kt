package com.moying.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

@Immutable
internal data class SubtitleCue(
    val startMillis: Long,
    val endMillis: Long,
    val text: String,
)

@Immutable
internal data class DialogueSearchHit(
    val startMillis: Long,
    val endMillis: Long,
    val text: String,
    val trackLabel: String,
)

@Immutable
internal data class SubtitleTrack(
    val name: String,
    val cues: List<SubtitleCue>,
) {
    // 记录此前最晚结束时刻，避免长字幕跨过多条短字幕后被固定回溯窗口漏掉。
    private val latestEnd = LongArray(cues.size).also { ends ->
        for (i in cues.indices) ends[i] = maxOf(if (i == 0) 0L else ends[i - 1], cues[i].endMillis)
    }

    fun activeTextAt(positionMillis: Long, offsetMillis: Long = 0L): String? =
        sampleAt(positionMillis, offsetMillis).text

    fun sampleAt(positionMillis: Long, offsetMillis: Long = 0L): SubtitleSample {
        val target = positionMillis + offsetMillis
        var low = 0
        var high = cues.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (cues[mid].startMillis <= target) low = mid + 1 else high = mid
        }
        var next = cues.getOrNull(low)?.startMillis ?: Long.MAX_VALUE
        var first = low
        while (first > 0 && latestEnd[first - 1] > target) first--
        var text: String? = null
        for (idx in first until low) {
            val cue = cues[idx]
            if (cue.endMillis <= target || cue.text.isBlank()) continue
            next = minOf(next, cue.endMillis)
            text = text?.let { it + "\n" + cue.text } ?: cue.text
        }
        return SubtitleSample(text, if (next == Long.MAX_VALUE) null else next - target)
    }

    /** 抽取当前进度前 [windowMillis] 毫秒内的连续去重台词流，供 AI 伴看理解上下文对白。 */
    fun recentDialogueWindow(
        positionMillis: Long,
        windowMillis: Long = 60_000L,
        offsetMillis: Long = 0L,
        maxChars: Int = 560,
    ): String {
        if (cues.isEmpty() || positionMillis < 0L) return ""
        val targetEnd = positionMillis + offsetMillis
        val targetStart = (targetEnd - windowMillis).coerceAtLeast(0L)
        val lines = ArrayList<String>()
        var lastLine = ""
        for (cue in cues) {
            if (cue.startMillis > targetEnd) break
            if (cue.endMillis < targetStart) continue
            val clean = cue.text.replace(Regex("""[\r\n]+"""), " ").replace(Regex("""\s{2,}"""), " ").trim()
            if (clean.isEmpty() || clean == lastLine) continue
            lines += clean
            lastLine = clean
        }
        if (lines.isEmpty()) return ""
        val kept = ArrayDeque<String>()
        var total = 0
        for (i in lines.lastIndex downTo 0) {
            val line = lines[i]
            val cost = line.length + if (kept.isEmpty()) 0 else 1
            if (total + cost > maxChars && kept.isNotEmpty()) break
            kept.addFirst(line.take(maxChars))
            total += cost
        }
        return kept.joinToString("\n")
    }
}

internal data class SubtitleSample(val text: String?, val untilChangeMillis: Long?)

/** 纯 Kotlin 台词检索引擎：在主/副字幕时间轴中做多词模糊搜索并按时间排序，支持一键定位跳转。 */
internal object SubtitleSearchEngine {
    fun search(
        primary: SubtitleTrack?,
        secondary: SubtitleTrack?,
        rawQuery: String,
        primaryOffsetMillis: Long = 0L,
        secondaryOffsetMillis: Long = 0L,
        limit: Int = 80,
    ): List<DialogueSearchHit> {
        val tokens = rawQuery.trim().lowercase(Locale.ROOT)
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val hits = ArrayList<DialogueSearchHit>()
        fun collect(track: SubtitleTrack?, label: String, offsetMs: Long) {
            if (track == null) return
            for (cue in track.cues) {
                val lower = cue.text.lowercase(Locale.ROOT)
                if (tokens.all { it in lower }) {
                    val seekTarget = (cue.startMillis - offsetMs).coerceAtLeast(0L)
                    hits += DialogueSearchHit(
                        startMillis = seekTarget,
                        endMillis = (cue.endMillis - offsetMs).coerceAtLeast(seekTarget),
                        text = cue.text.replace('\n', ' ').trim(),
                        trackLabel = label,
                    )
                }
            }
        }
        collect(primary, "主字幕", primaryOffsetMillis)
        collect(secondary, "副字幕", secondaryOffsetMillis)
        return hits.sortedBy { it.startMillis }.take(limit)
    }
}

@Immutable
internal data class SubtitleStyleConfig(
    val fontSizeSp: Float = 18f,
    val textColorArgb: Long = 0xFFFFFFFFL,
    val secondaryColorArgb: Long = 0xFFFFE57FL,
    val secondaryScale: Float = 0.84f,
    val dualWithEmbedded: Boolean = true,
    val outlineEnabled: Boolean = true,
    val backgroundAlpha: Float = 0.45f,
    val bottomMarginDp: Float = 24f,
    val offsetMillis: Long = 0L,
    val secondaryOffsetMillis: Long = 0L,
) {
    val textColor: Color get() = Color(textColorArgb.toInt())
    val secondaryTextColor: Color get() = Color(secondaryColorArgb.toInt())

    companion object {
        val FontSizeOptions = listOf(15f to "小", 18f to "标准", 22f to "大", 26f to "特大")
        val SecondaryScaleOptions = listOf(0.76f to "偏小", 0.84f to "适中", 0.94f to "等大")
        val ColorOptions = listOf(
            0xFFFFFFFFL to "纯白",
            0xFFFFE57FL to "暖黄",
            0xFF9BE7FFL to "冰蓝",
        )
        val BackgroundOptions = listOf(0f to "无底", 0.45f to "柔和", 0.78f to "高对比")
        val MarginOptions = listOf(12f to "偏低", 24f to "适中", 44f to "偏高")
        const val OffsetStepMillis = 500L
        const val FineOffsetStepMillis = 100L
        const val MaxAbsOffsetMillis = 60_000L
    }
}

internal object SubtitleStylePreferences {
    private const val PrefsFile = "moying-playback"
    private const val KeyFontSize = "subtitle-font-size"
    private const val KeyColor = "subtitle-color"
    private const val KeySecondaryColor = "subtitle-secondary-color"
    private const val KeySecondaryScale = "subtitle-secondary-scale"
    private const val KeyDualWithEmbedded = "subtitle-dual-embedded"
    private const val KeyOutline = "subtitle-outline"
    private const val KeyBgAlpha = "subtitle-bg-alpha"
    private const val KeyBottomMargin = "subtitle-bottom-margin"

    fun read(context: Context): SubtitleStyleConfig {
        val prefs = context.applicationContext.getSharedPreferences(PrefsFile, Context.MODE_PRIVATE)
        return SubtitleStyleConfig(
            fontSizeSp = prefs.getFloat(KeyFontSize, 18f).coerceIn(12f, 32f),
            textColorArgb = prefs.getLong(KeyColor, 0xFFFFFFFFL),
            secondaryColorArgb = prefs.getLong(KeySecondaryColor, 0xFFFFE57FL),
            secondaryScale = prefs.getFloat(KeySecondaryScale, 0.84f).coerceIn(0.65f, 1.05f),
            dualWithEmbedded = prefs.getBoolean(KeyDualWithEmbedded, true),
            outlineEnabled = prefs.getBoolean(KeyOutline, true),
            backgroundAlpha = prefs.getFloat(KeyBgAlpha, 0.45f).coerceIn(0f, 0.9f),
            bottomMarginDp = prefs.getFloat(KeyBottomMargin, 24f).coerceIn(8f, 64f),
            offsetMillis = 0L,
            secondaryOffsetMillis = 0L,
        )
    }

    fun write(context: Context, style: SubtitleStyleConfig) {
        context.applicationContext.getSharedPreferences(PrefsFile, Context.MODE_PRIVATE).edit()
            .putFloat(KeyFontSize, style.fontSizeSp.coerceIn(12f, 32f))
            .putLong(KeyColor, style.textColorArgb)
            .putLong(KeySecondaryColor, style.secondaryColorArgb)
            .putFloat(KeySecondaryScale, style.secondaryScale.coerceIn(0.65f, 1.05f))
            .putBoolean(KeyDualWithEmbedded, style.dualWithEmbedded)
            .putBoolean(KeyOutline, style.outlineEnabled)
            .putFloat(KeyBgAlpha, style.backgroundAlpha.coerceIn(0f, 0.9f))
            .putFloat(KeyBottomMargin, style.bottomMarginDp.coerceIn(8f, 64f))
            .apply()
    }
}

/**
 * 纯 Kotlin 外挂字幕解析器：支持 `.srt` / `.vtt` / `.ass` / `.ssa`，
 * 自动识别 UTF-8 / UTF-16 / GB18030 编码，清洗样式标签与换行转义。
 */
internal object SubtitleParser {
    private const val MaxSubtitleBytes = 8 * 1024 * 1024
    private val AssTagRegex = Regex("\\{[^}]*\\}")
    private val HtmlTagRegex = Regex("<[^>]+>")
    private val SrtTimeRegex = Regex(
        "(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})\\s*-->\\s*(\\d{1,2}):(\\d{2}):(\\d{2})[,.](\\d{1,3})",
    )
    private val VttShortTimeRegex = Regex(
        "(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})\\.(\\d{1,3})\\s*-->\\s*(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})\\.(\\d{1,3})",
    )

    fun decodeBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        val utf8Decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        runCatching { return utf8Decoder.decode(ByteBuffer.wrap(bytes)).toString() }
        val gb = runCatching { Charset.forName("GB18030") }.getOrElse { Charsets.UTF_8 }
        return String(bytes, gb)
    }

    fun parse(bytes: ByteArray, fileName: String): SubtitleTrack {
        val text = decodeBytes(bytes)
        return parseText(text, fileName)
    }

    fun parseText(raw: String, fileName: String): SubtitleTrack {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n').trimStart('\uFEFF')
        val lower = fileName.lowercase(Locale.ROOT)
        val cues = when {
            lower.endsWith(".ass") || lower.endsWith(".ssa") || normalized.contains("[Events]") -> parseAss(normalized)
            lower.endsWith(".vtt") || normalized.startsWith("WEBVTT") -> parseVttOrSrt(normalized, allowShortVtt = true)
            else -> parseVttOrSrt(normalized, allowShortVtt = true)
        }
        return SubtitleTrack(
            name = fileName.ifBlank { "外挂字幕" },
            cues = cues.sortedWith(compareBy<SubtitleCue> { it.startMillis }.thenBy { it.endMillis }),
        )
    }

    fun loadFromUri(context: Context, uri: Uri): SubtitleTrack {
        val app = context.applicationContext
        val name = queryDisplayName(app, uri) ?: uri.lastPathSegment?.substringAfterLast('/') ?: "外挂字幕"
        val stream = app.contentResolver.openInputStream(uri) ?: throw IOException("无法打开字幕文件")
        val bytes = stream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (out.size() + read > MaxSubtitleBytes) throw IllegalArgumentException("字幕文件过大（超过 8 MB）")
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
        val track = parse(bytes, name)
        if (track.cues.isEmpty()) throw IllegalArgumentException("未在文件中识别到有效字幕时间轴")
        return track
    }

    internal fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()

    private fun parseVttOrSrt(text: String, allowShortVtt: Boolean): List<SubtitleCue> {
        val lines = text.split('\n')
        val cues = ArrayList<SubtitleCue>(256)
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            val srtMatch = SrtTimeRegex.find(line)
            val vttMatch = if (srtMatch == null && allowShortVtt) VttShortTimeRegex.find(line) else null
            if (srtMatch != null || vttMatch != null) {
                val (startMs, endMs) = if (srtMatch != null) {
                    toMillis(
                        srtMatch.groupValues[1].toLong(),
                        srtMatch.groupValues[2].toLong(),
                        srtMatch.groupValues[3].toLong(),
                        parseFractionMillis(srtMatch.groupValues[4]),
                    ) to toMillis(
                        srtMatch.groupValues[5].toLong(),
                        srtMatch.groupValues[6].toLong(),
                        srtMatch.groupValues[7].toLong(),
                        parseFractionMillis(srtMatch.groupValues[8]),
                    )
                } else {
                    val m = vttMatch!!
                    toMillis(
                        m.groupValues[1].toLongOrNull() ?: 0L,
                        m.groupValues[2].toLong(),
                        m.groupValues[3].toLong(),
                        parseFractionMillis(m.groupValues[4]),
                    ) to toMillis(
                        m.groupValues[5].toLongOrNull() ?: 0L,
                        m.groupValues[6].toLong(),
                        m.groupValues[7].toLong(),
                        parseFractionMillis(m.groupValues[8]),
                    )
                }
                i++
                val body = ArrayList<String>(3)
                while (i < lines.size && lines[i].isNotBlank()) {
                    body += lines[i].trim()
                    i++
                }
                val cleaned = cleanHtmlText(body.joinToString("\n"))
                if (cleaned.isNotBlank() && endMs > startMs) {
                    cues += SubtitleCue(startMs, endMs, cleaned)
                }
            } else {
                i++
            }
        }
        return cues
    }

    private fun parseAss(text: String): List<SubtitleCue> {
        val cues = ArrayList<SubtitleCue>(256)
        var inEvents = false
        var startIdx = 1
        var endIdx = 2
        var textIdx = 9
        var columnCount = 10
        for (rawLine in text.split('\n')) {
            val line = rawLine.trim()
            if (line.startsWith('[') && line.endsWith(']')) {
                inEvents = line.equals("[Events]", ignoreCase = true)
                continue
            }
            if (!inEvents) continue
            if (line.startsWith("Format:", ignoreCase = true)) {
                val cols = line.substringAfter(':').split(',').map { it.trim().lowercase(Locale.ROOT) }
                columnCount = cols.size.coerceAtLeast(3)
                cols.indexOf("start").takeIf { it >= 0 }?.let { startIdx = it }
                cols.indexOf("end").takeIf { it >= 0 }?.let { endIdx = it }
                cols.indexOf("text").takeIf { it >= 0 }?.let { textIdx = it }
                continue
            }
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val payload = line.substringAfter(':').trimStart()
            val fields = payload.split(',', limit = columnCount)
            if (fields.size <= maxOf(startIdx, endIdx, textIdx)) continue
            val startMs = parseAssTimestamp(fields[startIdx].trim()) ?: continue
            val endMs = parseAssTimestamp(fields[endIdx].trim()) ?: continue
            val cleaned = cleanAssText(fields[textIdx])
            if (cleaned.isNotBlank() && endMs > startMs) {
                cues += SubtitleCue(startMs, endMs, cleaned)
            }
        }
        return cues
    }

    private fun parseAssTimestamp(value: String): Long? {
        val parts = value.split(':')
        if (parts.size != 3) return null
        val h = parts[0].trim().toLongOrNull() ?: return null
        val m = parts[1].trim().toLongOrNull() ?: return null
        val secParts = parts[2].trim().split('.', ',')
        val s = secParts[0].toLongOrNull() ?: return null
        val ms = parseFractionMillis(secParts.getOrElse(1) { "0" })
        return toMillis(h, m, s, ms)
    }

    private fun parseFractionMillis(raw: String): Long = when (raw.length) {
        0 -> 0L
        1 -> (raw.toLongOrNull() ?: 0L) * 100L
        2 -> (raw.toLongOrNull() ?: 0L) * 10L
        else -> raw.take(3).toLongOrNull() ?: 0L
    }

    private fun toMillis(h: Long, m: Long, s: Long, ms: Long): Long =
        ((h * 3600L + m * 60L + s) * 1000L + ms).coerceAtLeast(0L)

    private fun cleanHtmlText(raw: String): String =
        HtmlTagRegex.replace(raw, "")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

    private fun cleanAssText(raw: String): String =
        AssTagRegex.replace(raw, "")
            .replace("\\N", "\n")
            .replace("\\n", "\n")
            .replace("\\h", " ")
            .lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
}

/** 解析当前时刻主/副双语字幕输出（支持双外挂字幕，或外挂 + 内嵌字幕自动双语同屏）。 */
internal fun resolveDualSubtitleTexts(
    primaryExternal: SubtitleTrack?,
    secondaryExternal: SubtitleTrack?,
    embeddedCueText: String?,
    positionMillis: Long,
    style: SubtitleStyleConfig,
): Pair<String?, String?> {
    val primary = primaryExternal?.activeTextAt(positionMillis, style.offsetMillis)
    val secondaryExt = secondaryExternal?.activeTextAt(positionMillis, style.secondaryOffsetMillis)
    return combineSubtitleTexts(primaryExternal != null, secondaryExternal != null, primary, secondaryExt, embeddedCueText, style)
}

/** 构造当前时刻前 60 秒的连续字幕流（优先外挂时间轴，无外挂时回退至内嵌字幕滑窗缓冲）。 */
internal fun buildRecentSubtitleWindow(
    primaryExternal: SubtitleTrack?,
    secondaryExternal: SubtitleTrack?,
    embeddedHistory: List<Pair<Long, String>>,
    currentSubtitleText: String,
    positionMillis: Long,
    style: SubtitleStyleConfig,
    windowMillis: Long = 60_000L,
    maxChars: Int = 560,
): String {
    val fromPrimary = primaryExternal?.recentDialogueWindow(positionMillis, windowMillis, style.offsetMillis, maxChars).orEmpty()
    if (fromPrimary.isNotBlank()) return fromPrimary
    val fromSecondary = secondaryExternal?.recentDialogueWindow(positionMillis, windowMillis, style.secondaryOffsetMillis, maxChars).orEmpty()
    if (fromSecondary.isNotBlank()) return fromSecondary
    val startMs = (positionMillis - windowMillis).coerceAtLeast(0L)
    val lines = ArrayList<String>()
    var last = ""
    for ((ts, text) in embeddedHistory) {
        if (ts < startMs || ts > positionMillis + 1_500L) continue
        val clean = text.replace(Regex("""[\r\n]+"""), " ").replace(Regex("""\s{2,}"""), " ").trim()
        if (clean.isEmpty() || clean == last) continue
        lines += clean
        last = clean
    }
    val curClean = currentSubtitleText.replace(Regex("""[\r\n]+"""), " ").replace(Regex("""\s{2,}"""), " ").trim()
    if (curClean.isNotEmpty() && curClean != last) lines += curClean
    if (lines.size <= 1) return ""
    val kept = ArrayDeque<String>()
    var total = 0
    for (i in lines.lastIndex downTo 0) {
        val line = lines[i]
        val cost = line.length + if (kept.isEmpty()) 0 else 1
        if (total + cost > maxChars && kept.isNotEmpty()) break
        kept.addFirst(line.take(maxChars))
        total += cost
    }
    return kept.joinToString("\n")
}

internal fun combineSubtitleTexts(
    hasPrimary: Boolean,
    hasSecondary: Boolean,
    primary: String?,
    secondaryExt: String?,
    embeddedCueText: String?,
    style: SubtitleStyleConfig,
): Pair<String?, String?> {
    val embedded = embeddedCueText?.takeIf { it.isNotBlank() }
    val pair = when {
        hasPrimary && hasSecondary -> primary to secondaryExt
        hasPrimary && style.dualWithEmbedded && embedded != null -> primary to embedded
        hasPrimary -> primary to null
        hasSecondary && embedded != null && style.dualWithEmbedded -> embedded to secondaryExt
        hasSecondary -> secondaryExt to null
        else -> embedded to null
    }
    return if (pair.first != null && pair.first?.trim() == pair.second?.trim()) pair.first to null else pair
}

private enum class SubtitlePanelTab(val label: String) {
    TRACKS("字幕"),
    AUDIO("音轨"),
    SEARCH("台词"),
    STYLE("样式"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleAndTracksPanelContent(
    externalTrack: SubtitleTrack?,
    secondaryTrack: SubtitleTrack? = null,
    externalNotice: String?,
    audioTracks: List<MediaTrackOption>,
    embeddedSubtitles: List<MediaTrackOption>,
    style: SubtitleStyleConfig,
    onImportExternal: () -> Unit,
    onClearExternal: () -> Unit,
    onImportSecondary: (() -> Unit)? = null,
    onClearSecondary: (() -> Unit)? = null,
    onSeekToCue: ((Long) -> Unit)? = null,
    onSelectAudio: (MediaTrackOption) -> Unit,
    onSelectEmbeddedSubtitle: (MediaTrackOption?) -> Unit,
    onStyleChange: (SubtitleStyleConfig) -> Unit,
    currentEngine: PlaybackEngine = PlaybackEngine.MEDIA3,
    onSwitchToMedia3: (() -> Unit)? = null,
) {
    var activeTab by remember { mutableStateOf(SubtitlePanelTab.TRACKS) }
    var searchQuery by remember { mutableStateOf("") }
    val onMedia = LocalVideoBackdrop.current != null
    val secondaryColor = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    val fieldFill = if (onMedia) VideoOverlayTokens.FieldFill else Theme.Glass.FieldFill
    val fieldBorder = if (onMedia) VideoOverlayTokens.FieldBorder else Theme.Colors.Border
    val primaryText = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
    val cardBg = if (onMedia) VideoOverlayTokens.CardSurface else Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.34f else 0.48f)
    Column(
        Modifier.fillMaxWidth().padding(Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
        ) {
            SubtitlePanelTab.entries.forEach { tab ->
                PlayerChip(
                    text = tab.label,
                    selected = activeTab == tab,
                    onClick = { activeTab = tab },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Column(
            Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            when (activeTab) {
                SubtitlePanelTab.TRACKS -> {
                    // 1. 主外挂字幕与时间偏移
                    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        AppText("主字幕 (.srt / .ass / .vtt)", style = Theme.Type.Label)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            ActionButton(
                                if (externalTrack == null) "导入主字幕" else "更换主字幕",
                                onImportExternal,
                                Modifier.weight(1f),
                            )
                            if (externalTrack != null) {
                                ActionButton("清除", onClearExternal, Modifier.weight(0.65f), primary = false)
                            }
                        }
                        if (externalTrack != null) {
                            AppText(
                                "已加载：${externalTrack.name}（${externalTrack.cues.size} 条）",
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Accent,
                                maxLines = 2,
                            )
                            SubtitleOffsetRow(
                                label = "主字幕偏移",
                                offsetMillis = style.offsetMillis,
                                onChange = { onStyleChange(style.copy(offsetMillis = it)) },
                            )
                        }
                    }

                    // 2. 副字幕（双语同屏）
                    if (onImportSecondary != null && onClearSecondary != null) {
                        SettingsDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            AppText("副字幕 · 双语同屏", style = Theme.Type.Label)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                ActionButton(
                                    if (secondaryTrack == null) "导入第二字幕" else "更换第二字幕",
                                    onImportSecondary,
                                    Modifier.weight(1f),
                                    primary = false,
                                )
                                if (secondaryTrack != null) {
                                    ActionButton("清除", onClearSecondary, Modifier.weight(0.65f), primary = false)
                                }
                            }
                            if (secondaryTrack != null) {
                                AppText(
                                    "副字幕：${secondaryTrack.name}（${secondaryTrack.cues.size} 条）",
                                    style = Theme.Type.Caption,
                                    color = Theme.Colors.Accent,
                                    maxLines = 2,
                                )
                                SubtitleOffsetRow(
                                    label = "副字幕偏移",
                                    offsetMillis = style.secondaryOffsetMillis,
                                    onChange = { onStyleChange(style.copy(secondaryOffsetMillis = it)) },
                                )
                            } else {
                                AppText("同时加载中/英两份字幕即可双语对照观影。", style = Theme.Type.Micro, color = Theme.Colors.Muted)
                            }
                        }
                    }

                    if (!externalNotice.isNullOrBlank()) {
                        AppText(externalNotice, style = Theme.Type.Caption, color = Theme.Colors.BatteryLow)
                    }

                    // 3. 内嵌字幕轨（支持与外挂字幕组成双语）
                    if (embeddedSubtitles.isNotEmpty()) {
                        SettingsDivider()
                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                            AppText("视频内嵌字幕", style = Theme.Type.Label)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                            ) {
                                val noneSelected = embeddedSubtitles.none { it.selected }
                                PlayerChip("关闭", { onSelectEmbeddedSubtitle(null) }, selected = noneSelected)
                                embeddedSubtitles.forEach { track ->
                                    PlayerChip(track.label, { onSelectEmbeddedSubtitle(track) }, selected = track.selected)
                                }
                            }
                            MoyingSwitch(
                                label = "外挂 + 内嵌双语并显",
                                subtitle = "仅导入一条外挂字幕时，自动与内嵌字幕上下双显",
                                checked = style.dualWithEmbedded,
                                onCheckedChange = { onStyleChange(style.copy(dualWithEmbedded = it)) },
                                horizontalPadding = Theme.Space.None,
                                verticalPadding = Theme.Space.XSmall,
                            )
                        }
                    }
                }

                SubtitlePanelTab.AUDIO -> {
                    if (audioTracks.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            AppText("当前片源音轨（${audioTracks.size}）", style = Theme.Type.Label)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                            ) {
                                audioTracks.forEach { track ->
                                    PlayerChip(track.label, { onSelectAudio(track) }, selected = track.selected)
                                }
                            }
                        }
                    } else if (currentEngine == PlaybackEngine.SYSTEM) {
                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            AppText("当前正在使用系统原生内核，不支持多音轨与内嵌字幕探测。", style = Theme.Type.Caption, color = secondaryColor)
                            if (onSwitchToMedia3 != null) {
                                ActionButton("切换至 Media3 解锁多音轨", onSwitchToMedia3, Modifier.fillMaxWidth())
                            }
                        }
                    } else {
                        AppText("当前视频仅包含单条默认音轨，暂无需切换。", style = Theme.Type.Caption, color = secondaryColor)
                    }
                }

                SubtitlePanelTab.SEARCH -> {
                    if (externalTrack == null && secondaryTrack == null) {
                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            AppText("台词搜索需先加载至少一条本地字幕（.srt / .ass / .vtt）。", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                            ActionButton("导入字幕开始搜索", onImportExternal, Modifier.fillMaxWidth())
                        }
                    } else {
                        val inputShape = RoundedCornerShape(Theme.Radius.Control)
                        Box(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 42.dp)
                                .clip(inputShape)
                                .background(fieldFill)
                                .border(Theme.Space.Hairline, fieldBorder, inputShape)
                                .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (searchQuery.isEmpty()) {
                                AppText("输入台词关键词（支持空格多词搜索）", style = Theme.Type.Caption, color = secondaryColor)
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = Theme.Type.Body.copy(color = primaryText),
                                cursorBrush = SolidColor(Theme.Colors.Accent),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        val hits = remember(externalTrack, secondaryTrack, searchQuery, style.offsetMillis, style.secondaryOffsetMillis) {
                            SubtitleSearchEngine.search(
                                primary = externalTrack,
                                secondary = secondaryTrack,
                                rawQuery = searchQuery,
                                primaryOffsetMillis = style.offsetMillis,
                                secondaryOffsetMillis = style.secondaryOffsetMillis,
                            )
                        }
                        if (searchQuery.isBlank()) {
                            AppText("已索引 ${(externalTrack?.cues?.size ?: 0) + (secondaryTrack?.cues?.size ?: 0)} 条台词，输入关键字即可直达对应画面。", style = Theme.Type.Micro, color = secondaryColor)
                        } else if (hits.isEmpty()) {
                            AppText("未找到包含「$searchQuery」的台词。", style = Theme.Type.Caption, color = secondaryColor)
                        } else {
                            AppText("找到 ${hits.size} 条匹配台词 · 点击立即跳转画面", style = Theme.Type.Micro, color = Theme.Colors.Accent)
                            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                                hits.forEach { hit ->
                                    val hitShape = RoundedCornerShape(12.dp)
                                    Row(
                                        Modifier.fillMaxWidth()
                                            .clip(hitShape)
                                            .background(cardBg)
                                            .hapticClickable { onSeekToCue?.invoke(hit.startMillis) }
                                            .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.Small),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                    ) {
                                        AppText(
                                            formatTime(hit.startMillis),
                                            style = Theme.Type.NumericMicro,
                                            color = Theme.Colors.Accent,
                                        )
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            AppText(hit.text, style = Theme.Type.Caption, color = primaryText, maxLines = 3)
                                            if (secondaryTrack != null) {
                                                AppText(hit.trackLabel, style = Theme.Type.Micro, color = secondaryColor)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                SubtitlePanelTab.STYLE -> {
                    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        SubtitleStylePreview(style)
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AppText("字号", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 6.dp))
                            SubtitleStyleConfig.FontSizeOptions.forEach { (spVal, label) ->
                                PlayerChip(label, { onStyleChange(style.copy(fontSizeSp = spVal)) }, selected = style.fontSizeSp == spVal)
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AppText("主色", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 6.dp))
                            SubtitleStyleConfig.ColorOptions.forEach { (argb, label) ->
                                PlayerChip(label, { onStyleChange(style.copy(textColorArgb = argb)) }, selected = style.textColorArgb == argb)
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AppText("副色", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 6.dp))
                            SubtitleStyleConfig.ColorOptions.forEach { (argb, label) ->
                                PlayerChip(label, { onStyleChange(style.copy(secondaryColorArgb = argb)) }, selected = style.secondaryColorArgb == argb)
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AppText("副字号", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 6.dp))
                            SubtitleStyleConfig.SecondaryScaleOptions.forEach { (ratio, label) ->
                                PlayerChip(label, { onStyleChange(style.copy(secondaryScale = ratio)) }, selected = kotlin.math.abs(style.secondaryScale - ratio) < 0.02f)
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AppText("底框", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 6.dp))
                            SubtitleStyleConfig.BackgroundOptions.forEach { (alphaVal, label) ->
                                PlayerChip(label, { onStyleChange(style.copy(backgroundAlpha = alphaVal)) }, selected = style.backgroundAlpha == alphaVal)
                            }
                        }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AppText("位置", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 6.dp))
                            SubtitleStyleConfig.MarginOptions.forEach { (dpVal, label) ->
                                PlayerChip(label, { onStyleChange(style.copy(bottomMarginDp = dpVal)) }, selected = style.bottomMarginDp == dpVal)
                            }
                        }
                        MoyingSwitch(
                            label = "文字描边阴影",
                            subtitle = "在亮画面上保持高对比度清晰可读",
                            checked = style.outlineEnabled,
                            onCheckedChange = { onStyleChange(style.copy(outlineEnabled = it)) },
                            horizontalPadding = Theme.Space.None,
                            verticalPadding = Theme.Space.XSmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubtitleOffsetRow(
    label: String,
    offsetMillis: Long,
    onChange: (Long) -> Unit,
) {
    SyncOffsetControl(label, offsetMillis, SubtitleStyleConfig.MaxAbsOffsetMillis,
        SubtitleStyleConfig.FineOffsetStepMillis, SubtitleStyleConfig.OffsetStepMillis, onChange)
}
