package com.moying.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

// 静态调谐刻度。指针只随真实观看进度变化，滚动和待机时不启动动画。
@Composable
internal fun LibraryTuningScale(progress: Float, modifier: Modifier) {
    val ink = Theme.Colors.Accent
    val rest = Theme.Colors.Secondary.copy(alpha = .42f)
    Canvas(modifier) {
        val count = (size.width / 4.dp.toPx()).toInt().coerceIn(6, 72)
        val step = size.width / count
        val head = progress.coerceIn(0f, 1f) * size.width
        repeat(count) { i ->
            val x = (i + .5f) * step
            val dy = size.height * if (i % 5 == 0) .42f else .23f
            drawLine(if (x <= head) ink else rest, Offset(x, center.y - dy), Offset(x, center.y + dy), 1.dp.toPx())
        }
        val half = 1.dp.toPx().coerceAtMost(size.width * .5f)
        val x = head.coerceIn(half, size.width - half)
        drawLine(ink, Offset(x, 0f), Offset(x, size.height), 2 * half)
    }
}

// 只装饰图片边缘，不移动上层的追更徽标、状态和影片转场锚点。
internal fun Modifier.libraryPosterTrim(): Modifier = when (Theme.stylePack) {
    AppStylePack.CONTACT -> {
        val strip = Theme.Colors.Black.copy(alpha = .82f)
        val holes = Theme.Colors.OnMedia.copy(alpha = .82f)
        drawWithContent {
            drawContent()
            val step = size.width / 9f
            val height = (step * .68f).coerceAtMost(6.dp.toPx())
            repeat(2) { side ->
                val y = if (side == 0) 0f else size.height - height
                drawRect(strip, Offset(0f, y), Size(size.width, height))
                repeat(9) { i ->
                    drawRect(holes, Offset((i + .28f) * step, y + height * .22f), Size(step * .44f, height * .56f))
                }
            }
        }
    }
    AppStylePack.THEATRE -> {
        val trim = Theme.Colors.Accent
        drawWithContent {
            drawContent()
            val inset = 3.dp.toPx()
            if (size.minDimension > inset * 2) {
                drawRect(trim.copy(alpha = .8f), Offset(inset, inset),
                    Size(size.width - 2 * inset, size.height - 2 * inset), style = Stroke(.8.dp.toPx()))
            }
        }
    }
    else -> this
}

@Composable
internal fun LibraryHistoryGroup(title: String, count: Int) {
    val pack = Theme.stylePack
    val modifier = Modifier.padding(top = Theme.Space.XSmall, start = Theme.Space.XSmall)
    if (pack != AppStylePack.JOURNAL && pack != AppStylePack.CONTACT &&
        pack != AppStylePack.RADIO && pack != AppStylePack.THEATRE) {
        WallpaperText(title, style = Theme.Type.Label, color = Theme.Colors.Secondary, modifier = modifier)
        return
    }
    val accent = Theme.Colors.Accent
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        WallpaperText(title, style = Theme.Type.Label, color = accent)
        if (pack == AppStylePack.CONTACT) {
            Perforation(accent.copy(alpha = .55f), Modifier.weight(1f))
        } else {
            Spacer(Modifier.weight(1f).height(Theme.Space.Hairline).background(accent.copy(alpha = .34f)))
        }
        WallpaperText("$count 部", style = Theme.Type.NumericCaption, color = Theme.Colors.Secondary)
    }
}
