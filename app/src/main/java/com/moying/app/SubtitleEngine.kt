package com.moying.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
internal data class SubtitleTrack(
    val name: String,
    val cues: List<SubtitleCue>,
) {
    /** O(log N) 二分定位当前播放时刻命中的字幕文本（支持正负时间偏移与多行重叠字幕）。 */
    fun activeTextAt(positionMillis: Long, offsetMillis: Long = 0L): String? {
        if (cues.isEmpty()) return null
        val target = positionMillis + offsetMillis
        if (target < 0L) return null
        var low = 0
        var high = cues.lastIndex
        var upperBound = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (cues[mid].startMillis <= target) {
                upperBound = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        if (upperBound < 0) return null
        val active = ArrayList<String>(2)
        // 向前回溯最多 8 条覆盖重叠字幕，同时保持毫秒级 O(1) 渲染开销。
        val scanStart = (upperBound - 8).coerceAtLeast(0)
        for (idx in scanStart..upperBound) {
            val cue = cues[idx]
            if (target in cue.startMillis..cue.endMillis && cue.text.isNotBlank()) {
                active += cue.text
            }
        }
        return if (active.isEmpty()) null else active.joinToString("\n")
    }
}

@Immutable
internal data class SubtitleStyleConfig(
    val fontSizeSp: Float = 18f,
    val textColorArgb: Long = 0xFFFFFFFFL,
    val outlineEnabled: Boolean = true,
    val backgroundAlpha: Float = 0.45f,
    val bottomMarginDp: Float = 24f,
    val offsetMillis: Long = 0L,
) {
    val textColor: Color get() = Color(textColorArgb.toInt())

    companion object {
        val FontSizeOptions = listOf(15f to "小", 18f to "标准", 22f to "大", 26f to "特大")
        val ColorOptions = listOf(
            0xFFFFFFFFL to "纯白",
            0xFFFFE57FL to "暖黄",
            0xFF9BE7FFL to "冰蓝",
        )
        val BackgroundOptions = listOf(0f to "无底", 0.45f to "柔和", 0.78f to "高对比")
        val MarginOptions = listOf(12f to "偏低", 24f to "适中", 44f to "偏高")
        const val OffsetStepMillis = 500L
        const val MaxAbsOffsetMillis = 10_000L
    }
}

internal object SubtitleStylePreferences {
    private const val PrefsFile = "moying-playback"
    private const val KeyFontSize = "subtitle-font-size"
    private const val KeyColor = "subtitle-color"
    private const val KeyOutline = "subtitle-outline"
    private const val KeyBgAlpha = "subtitle-bg-alpha"
    private const val KeyBottomMargin = "subtitle-bottom-margin"

    fun read(context: Context): SubtitleStyleConfig {
        val prefs = context.applicationContext.getSharedPreferences(PrefsFile, Context.MODE_PRIVATE)
        return SubtitleStyleConfig(
            fontSizeSp = prefs.getFloat(KeyFontSize, 18f).coerceIn(12f, 32f),
            textColorArgb = prefs.getLong(KeyColor, 0xFFFFFFFFL),
            outlineEnabled = prefs.getBoolean(KeyOutline, true),
            backgroundAlpha = prefs.getFloat(KeyBgAlpha, 0.45f).coerceIn(0f, 0.9f),
            bottomMarginDp = prefs.getFloat(KeyBottomMargin, 24f).coerceIn(8f, 64f),
            offsetMillis = 0L,
        )
    }

    fun write(context: Context, style: SubtitleStyleConfig) {
        context.applicationContext.getSharedPreferences(PrefsFile, Context.MODE_PRIVATE).edit()
            .putFloat(KeyFontSize, style.fontSizeSp.coerceIn(12f, 32f))
            .putLong(KeyColor, style.textColorArgb)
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

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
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

/** 叠加在视频画布上的自定义样式字幕层（同时承接外挂字幕与 Media3 内嵌字幕）。 */
@Composable
internal fun SubtitleOverlay(
    text: String?,
    style: SubtitleStyleConfig,
    controlsVisible: Boolean,
    fullscreen: Boolean,
    modifier: Modifier = Modifier,
) {
    val liftDp = if (controlsVisible) {
        if (fullscreen) Theme.Size.PlayerControlsHeight + 16.dp else 12.dp
    } else 0.dp
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                start = Theme.Space.Page,
                end = Theme.Space.Page,
                bottom = style.bottomMarginDp.dp + liftDp,
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = !text.isNullOrBlank(),
            enter = fadeIn(AppleMotion.floatSnappy(LocalReducedMotion.current)),
            exit = fadeOut(AppleMotion.floatSnappy(LocalReducedMotion.current)),
        ) {
            val shown = text.orEmpty()
            val pillShape = RoundedCornerShape(8.dp)
            Box(
                Modifier
                    .then(
                        if (style.backgroundAlpha > 0.01f) {
                            Modifier.clip(pillShape).background(Color.Black.copy(alpha = style.backgroundAlpha))
                        } else Modifier,
                    )
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = shown,
                    style = TextStyle(
                        color = style.textColor,
                        fontSize = style.fontSizeSp.sp,
                        lineHeight = (style.fontSizeSp * 1.32f).sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        shadow = if (style.outlineEnabled) {
                            Shadow(Color.Black.copy(alpha = 0.92f), offset = Offset(0f, 1.5f), blurRadius = 4f)
                        } else null,
                    ),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleAndTracksPanelContent(
    externalTrack: SubtitleTrack?,
    externalNotice: String?,
    audioTracks: List<MediaTrackOption>,
    embeddedSubtitles: List<MediaTrackOption>,
    style: SubtitleStyleConfig,
    onImportExternal: () -> Unit,
    onClearExternal: () -> Unit,
    onSelectAudio: (MediaTrackOption) -> Unit,
    onSelectEmbeddedSubtitle: (MediaTrackOption?) -> Unit,
    onStyleChange: (SubtitleStyleConfig) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        // 1. 外挂字幕与时间偏移
        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
            AppText("外挂字幕 (.srt / .ass / .vtt)", style = Theme.Type.Label)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                ActionButton(
                    if (externalTrack == null) "导入本地字幕" else "更换字幕",
                    onImportExternal,
                    Modifier.weight(1f),
                )
                if (externalTrack != null) {
                    ActionButton("清除字幕", onClearExternal, Modifier.weight(1f), primary = false)
                }
            }
            if (externalTrack != null) {
                AppText(
                    "已加载：${externalTrack.name}（${externalTrack.cues.size} 条时间轴）",
                    style = Theme.Type.Caption,
                    color = Theme.Colors.Accent,
                    maxLines = 2,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    AppText("时间偏移", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
                    PlayerChip("-0.5s", {
                        val next = (style.offsetMillis - SubtitleStyleConfig.OffsetStepMillis)
                            .coerceAtLeast(-SubtitleStyleConfig.MaxAbsOffsetMillis)
                        onStyleChange(style.copy(offsetMillis = next))
                    })
                    PlayerChip(
                        String.format(Locale.ROOT, "%+.1fs", style.offsetMillis / 1000f),
                        { onStyleChange(style.copy(offsetMillis = 0L)) },
                        selected = style.offsetMillis != 0L,
                    )
                    PlayerChip("+0.5s", {
                        val next = (style.offsetMillis + SubtitleStyleConfig.OffsetStepMillis)
                            .coerceAtMost(SubtitleStyleConfig.MaxAbsOffsetMillis)
                        onStyleChange(style.copy(offsetMillis = next))
                    })
                }
            } else if (!externalNotice.isNullOrBlank()) {
                AppText(externalNotice, style = Theme.Type.Caption, color = Theme.Colors.BatteryLow)
            }
        }

        // 2. 内嵌字幕轨（Media3 检测到多轨或内嵌轨时展示）
        if (embeddedSubtitles.isNotEmpty()) {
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
            }
        }

        // 3. 音轨切换
        if (audioTracks.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                AppText("音轨切换", style = Theme.Type.Label)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    audioTracks.forEach { track ->
                        PlayerChip(track.label, { onSelectAudio(track) }, selected = track.selected)
                    }
                }
            }
        }

        // 4. 字幕样式定制
        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
            AppText("字幕样式", style = Theme.Type.Label)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AppText("字号", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
                SubtitleStyleConfig.FontSizeOptions.forEach { (spVal, label) ->
                    PlayerChip(label, { onStyleChange(style.copy(fontSizeSp = spVal)) }, selected = style.fontSizeSp == spVal)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AppText("颜色", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
                SubtitleStyleConfig.ColorOptions.forEach { (argb, label) ->
                    PlayerChip(label, { onStyleChange(style.copy(textColorArgb = argb)) }, selected = style.textColorArgb == argb)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AppText("底框", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
                SubtitleStyleConfig.BackgroundOptions.forEach { (alphaVal, label) ->
                    PlayerChip(label, { onStyleChange(style.copy(backgroundAlpha = alphaVal)) }, selected = style.backgroundAlpha == alphaVal)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AppText("位置", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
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
