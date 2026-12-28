package com.moying.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface

/** A separate print layout. Only the anonymous issue summary can be drawn here. */
internal fun drawIssueCard(card: IssueCard): Bitmap {
    val result = Bitmap.createBitmap(1080, 1440, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    val paper = 0xFFF6F0DE.toInt()
    val ink = 0xFF1B302F.toInt()
    val sea = 0xFF41716B.toInt()
    val red = 0xFFBD3C2C.toInt()
    val bold = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    fun line(y: Float, thickness: Float = 3f) {
        brush.color = ink
        canvas.drawRect(66f, y, 1014f, y + thickness, brush)
    }
    fun text(value: String, x: Float, y: Float, size: Float, color: Int = ink,
             face: Typeface = Typeface.DEFAULT, align: Paint.Align = Paint.Align.LEFT) {
        brush.color = color
        brush.textSize = size
        brush.typeface = face
        brush.textAlign = align
        canvas.drawText(value, x, y, brush)
    }
    canvas.drawColor(paper)
    text("墨映周刊", 62f, 172f, 114f, ink, bold)
    text(issueNumber(card.monday), 1014f, 117f, 38f, red, Typeface.DEFAULT_BOLD, Paint.Align.RIGHT)
    text(issueDates(card.monday), 1014f, 172f, 32f, ink, Typeface.MONOSPACE, Paint.Align.RIGHT)
    line(215f, 8f)
    line(232f)

    // A sun setting behind the hills, framed by the perforations of a film strip.
    canvas.save()
    canvas.clipRect(66f, 275f, 1014f, 975f)
    canvas.drawColor(ink)
    brush.color = 0xFFF0D59C.toInt()
    canvas.drawRect(66f, 336f, 1014f, 914f, brush)
    brush.color = red
    canvas.drawCircle(687f, 566f, 171f, brush)
    fun hills(y: Float, shift: Float, color: Int) {
        brush.color = color
        canvas.drawPath(Path().apply {
            moveTo(60f, y)
            cubicTo(343f, y - shift, 615f, y + shift, 1020f, y - 68f)
            lineTo(1020f, 915f)
            lineTo(60f, 915f)
            close()
        }, brush)
    }
    hills(666f, -190f, sea)
    hills(784f, 296f, ink)
    brush.color = paper
    repeat(16) { i ->
        val left = 82f + i * 59f
        for (top in listOf(294f, 934f)) canvas.drawRoundRect(left, top, left + 31f, top + 22f, 4f, 4f, brush)
    }
    text("光 影 手 记", 115f, 865f, 38f, paper, bold)
    canvas.restore()

    text("观影天数", 78f, 1072f, 38f)
    text("本周票根", 578f, 1072f, 38f)
    text(card.activeDays.toString().padStart(2, '0'), 70f, 1240f, 152f, ink, bold)
    text(card.ticketCount.toString().padStart(2, '0'), 570f, 1240f, 152f, red, bold)
    line(1290f)
    text("墨映  /  私人放映室", 68f, 1363f, 32f)
    text("MOYING   WEEKLY", 1012f, 1363f, 30f, ink, Typeface.MONOSPACE, Paint.Align.RIGHT)
    return result
}
