package com.moying.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** 只在构造主题色板时计算。输入为不透明 sRGB 色，动态玻璃上的最终像素仍需单独检验。 */
internal object ThemeContrast {
    private const val Target = 4.5f
    private val Ink = Color(0xFF0B1019)
    private val Paper = Color(0xFFF7F9FF)

    fun ratio(first: Color, second: Color): Float {
        val a = first.luminance() + .05f
        val b = second.luminance() + .05f
        return maxOf(a, b) / minOf(a, b)
    }

    fun foreground(fill: Color): Color = when {
        ratio(fill, Ink) >= Target -> Ink
        ratio(fill, Paper) >= Target -> Paper
        ratio(fill, Color.Black) > ratio(fill, Color.White) -> Color.Black
        else -> Color.White
    }

    /** 选择最难读的同类底色，沿原色到黑/白的方向仅移动到合格点。 */
    fun readable(original: Color, background: Color, surface: Color, elevated: Color): Color {
        val lightText = background.luminance() < .18f
        val a = surface.luminance()
        val b = elevated.luminance()
        val panel = if ((a > b) == lightText) surface else elevated
        val base = if ((background.luminance() > panel.luminance()) == lightText) background else panel
        if (ratio(original, base) >= Target) return original
        val endpoint = if (lightText) Color.White else Color.Black
        if (ratio(endpoint, base) < Target) return original // 明暗主题切换的中间帧保留原插值
        var lo = 0f
        var hi = 1f
        var best = endpoint
        repeat(9) {
            val t = (lo + hi) / 2f
            fun blend(v: Float) = v * (1f - t) + t * endpoint.red
            val trial = Color(blend(original.red), blend(original.green), blend(original.blue))
            if (ratio(trial, base) >= Target) {
                best = trial
                hi = t
            } else lo = t
        }
        return best
    }
}
