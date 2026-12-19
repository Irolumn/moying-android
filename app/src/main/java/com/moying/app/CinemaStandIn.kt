package com.moying.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp

/** 海报缺失或等待下载时，用本地绘制的山色与水面作封面。色组与构图由影片标识决定。 */
private data class Horizon(val sky: Color, val light: Color, val ink: Color)

private val horizons = listOf(
    Horizon(Color(0xFF173555), Color(0xFFF3BA98), Color(0xFF0E213C)),
    Horizon(Color(0xFF163A48), Color(0xFF94DFCE), Color(0xFF092331)),
    Horizon(Color(0xFF433262), Color(0xFFEF9B99), Color(0xFF231B3D)),
    Horizon(Color(0xFF272F60), Color(0xFF91C4FF), Color(0xFF0F1D3C)),
    Horizon(Color(0xFF653042), Color(0xFFFFCA83), Color(0xFF2D1927)),
)

@Composable
internal fun CinemaStandIn(id: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().drawWithCache {
        val seed = id.hashCode()
        val (sky, light, ink) = horizons[Math.floorMod(seed, horizons.size)]
        val w = size.width
        val h = size.height
        val center = Offset(w * (0.30f + ((seed ushr 5) % 41) / 100f), h * 0.38f)
        val radius = size.minDimension * 0.13f
        val skyWash = Brush.verticalGradient(0f to sky, 0.55f to light, 1f to ink)
        val glow = Brush.radialGradient(
            listOf(light.copy(alpha = 0.8f), Color.Transparent), center, radius * 3.2f + 1f,
        )
        val ridges = List(3) { i ->
            val direction = if ((i + seed) % 2 == 0) 1f else -1f
            val y = h * (0.48f + i * 0.055f)
            val slope = direction * h * (0.10f + ((seed ushr 7) % 8) / 100f)
            Path().apply {
                moveTo(0f, y - slope)
                cubicTo(w * .23f, y - slope * .8f, w * .51f, y + slope, w * .70f, y)
                quadraticTo(w * .87f, y + slope * .5f, w, y + slope)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
        }
        val water = Brush.verticalGradient(
            listOf(lerp(light, ink, 0.52f), ink), startY = h * .62f, endY = h,
        )
        onDrawBehind {
            drawRect(skyWash)
            drawCircle(glow, radius * 3.2f, center)
            drawCircle(Color(0xFFFFF2D9), radius, center)
            ridges.forEachIndexed { index, ridge ->
                drawPath(ridge, lerp(light, ink, .45f + .24f * index))
            }
            drawRect(water, Offset(0f, h * .62f), Size(w, h * .38f))
            repeat(11) { i ->
                val y = h * (.625f + i * .014f)
                val x = center.x + (i % 3 - 1) * w * .022f
                val span = radius * (1.15f - i * .072f)
                drawLine(light.copy(alpha = .72f - i * .056f), Offset(x - span, y), Offset(x + span, y), h * .004f)
            }
        }
    })
}
