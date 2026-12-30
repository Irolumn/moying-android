package com.moying.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun shareAnnualCard(
    context: Context, report: AnnualWatchReport, name: String, letter: String?,
): Boolean {
    val bitmap = withContext(Dispatchers.Default) {
        runCatching { renderAnnualCard(report, name, letter) }.getOrNull()
    } ?: return false
    return try {
        shareCardImage(context, bitmap, "moying-annual", "我的 ${report.year} 年墨映观影报告", "分享年度观影报告")
    } finally { bitmap.recycle() }
}

internal fun renderAnnualCard(data: AnnualWatchReport, name: String, letter: String?): Bitmap {
    val ink = Color.rgb(49, 36, 31)
    val muted = Color.rgb(107, 91, 79)
    val red = Color.rgb(152, 51, 37)
    val cream = Color.rgb(255, 249, 234)
    val wash = Color.rgb(237, 220, 198)
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 36f; color = ink }
    val text = letter ?: data.note()
    // Auto-extend the share poster to fit the full heartfelt annual letter without a 14-line cutoff.
    val note = StaticLayout.Builder.obtain(text, 0, text.length, paint, 912)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(12f, 1.05f)
        .build()
    val maxCanvasHeight = 9600
    val footerReserve = 136
    val noteTop = 1316f
    val visibleNoteHeight = note.height.coerceAtMost(maxCanvasHeight - noteTop.toInt() - footerReserve)
    val h = (noteTop.toInt() + visibleNoteHeight + footerReserve).coerceAtMost(maxCanvasHeight)
    val result = Bitmap.createBitmap(1080, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    canvas.drawColor(cream)
    val pen = TextPaint(Paint.ANTI_ALIAS_FLAG)
    fun label(value: String, x: Float, baseline: Float, size: Float, tint: Int = ink,
              width: Float = 912f, bold: Boolean = false, right: Boolean = false) {
        pen.color = tint
        pen.textSize = size
        pen.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        pen.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        canvas.drawText(TextUtils.ellipsize(value, pen, width, TextUtils.TruncateAt.END).toString(), x, baseline, pen)
    }
    fun rule(y: Float) {
        pen.color = wash
        canvas.drawRect(84f, y, 996f, y + 3f, pen)
    }
    pen.color = red
    canvas.drawRect(0f, 0f, 1080f, 24f, pen)
    label("墨 映     /     年度观影报告", 84f, 116f, 38f, red, bold = true)
    label(data.year.toString(), 996f, 120f, 62f, red, bold = true, right = true)
    rule(164f)
    label(if (data.clocked) WatchStatsEngine.formatDurationZh(data.seconds) else "${data.films.size} 部作品",
        84f, 300f, 90f, bold = true)
    val detail = if (data.clocked) "${data.films.size} 部作品   ·   观影 ${data.measuredDays} 天   ·   最长连续 ${data.longestStreak} 天"
        else "仍在收藏 ${data.favoriteCount} 部"
    label(detail, 84f, 378f, 39f, muted)
    label(data.range, 84f, 441f, 30f, muted)
    label(if (data.clocked) "每月观影时长" else "每月留下记录的作品", 84f, 552f, 39f, bold = true)
    fun metric(point: AnnualMonth) = if (data.clocked) point.seconds else point.count.toLong()
    val max = data.months.maxOf(::metric).coerceAtLeast(1L)
    data.months.forEachIndexed { i, point ->
        val left = 96f + i * 76f
        val value = metric(point)
        val height = if (value <= 0L) 6f else (184f * value / max).coerceAtLeast(15f)
        pen.color = if (point == data.peak) red else if (value > 0L) Color.rgb(202, 135, 106) else wash
        canvas.drawRoundRect(left, 778f - height, left + 48f, 778f, 12f, 12f, pen)
        label(point.number.toString(), left + if (i >= 9) 6f else 15f, 826f, 28f, muted)
    }
    rule(882f)
    label(if (data.clocked) "看得最久的作品" else "最近的观看记录", 84f, 958f, 39f, bold = true)
    data.ranked.take(3).forEachIndexed { index, film ->
        val y = 1032f + index * 62f
        label("0${index + 1}", 84f, y, 36f, red, bold = true)
        label(film.title, 158f, y, 36f, width = 520f)
        val suffix = if (data.clocked) WatchStatsEngine.formatDurationZh(film.seconds) else "${film.latest.monthValue} 月 ${film.latest.dayOfMonth} 日"
        label(suffix, 996f, y, 30f, muted, width = 295f, right = true)
    }
    rule(1204f)
    label(if (letter == null) "这一年的片单" else "来自${name}的信", 84f, 1280f, 39f, red, bold = true)
    canvas.save()
    canvas.clipRect(84f, noteTop, 996f, noteTop + visibleNoteHeight)
    canvas.translate(84f, noteTop)
    note.draw(canvas)
    canvas.restore()
    label("仅依据本机保留的记录  ·  不含本机视频", 84f, h - 48f, 27f, muted)
    return result
}
