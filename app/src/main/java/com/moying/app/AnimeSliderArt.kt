package com.moying.app

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 缓存精绘透明背景二次元滑块挂件（每枚仅 192×192 WebP，内存占用极低、零重复解码）。 */
internal object SliderThumbSprites {
    private val cache = ConcurrentHashMap<SliderSkin, ImageBitmap>()

    internal fun assetPathFor(skin: SliderSkin): String? = when (skin) {
        SliderSkin.SAKURA_PINWHEEL -> "thumbs/sakura.webp"
        SliderSkin.NEKO_EARS -> "thumbs/neko.webp"
        SliderSkin.STAR_COMET -> "thumbs/star.webp"
        SliderSkin.CYBER_PRISM -> "thumbs/cyber.webp"
        SliderSkin.INK_RIPPLE -> "thumbs/ink_ripple.webp"
        SliderSkin.JELLY_GLOW -> "thumbs/jelly_glow.webp"
        SliderSkin.FILM_REEL -> "thumbs/film_reel.webp"
        SliderSkin.LIQUID_GLASS, SliderSkin.FOLLOW_THEME -> null
    }

    fun get(context: Context, skin: SliderSkin): ImageBitmap? {
        val path = assetPathFor(skin) ?: return null
        cache[skin]?.let { return it }
        val decoded = runCatching {
            context.applicationContext.assets.open(path).use { stream ->
                BitmapFactory.decodeStream(stream)?.asImageBitmap()
            }
        }.getOrNull() ?: return null
        cache.putIfAbsent(skin, decoded)
        return cache[skin] ?: decoded
    }
}

@Composable
internal fun rememberSliderThumbSprite(skin: SliderSkin): ImageBitmap? {
    val context = LocalContext.current
    return remember(skin) { SliderThumbSprites.get(context, skin) }
}

/**
 * 二次元与动画风可替换滑块皮肤渲染引擎：
 * - 零位图开销、纯 Compose Canvas 矢量动画，120Hz 跟手无锯齿；
 * - 固定 6 槽位微粒子缓冲，拖动期间零对象分配、松手自动淡出并停止帧循环。
 */
internal class SliderTrailState {
    private class Slot {
        var active = false
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var birthNanos = 0L
        var size = 4f
        var rotation = 0f
        var spin = 0f
        var variant = 0
    }

    private val slots = Array(6) { Slot() }
    private var cursor = 0
    private var lastEmitX = Float.NaN
    private var lastEmitNanos = 0L
    var frameNanos by mutableLongStateOf(0L)
        private set

    fun hasAlive(nowNanos: Long): Boolean {
        for (slot in slots) {
            if (slot.active && nowNanos - slot.birthNanos < ParticleLifeNanos) return true
        }
        return false
    }

    fun emitIfMoved(x: Float, y: Float, velocityX: Float, nowNanos: Long) {
        if (!lastEmitX.isNaN() && abs(x - lastEmitX) < 12f && nowNanos - lastEmitNanos < 45_000_000L) return
        lastEmitX = x
        lastEmitNanos = nowNanos
        val slot = slots[cursor]
        cursor = (cursor + 1) % slots.size
        val dir = when {
            velocityX > 0.15f -> -1f
            velocityX < -0.15f -> 1f
            else -> if (cursor % 2 == 0) -1f else 1f
        }
        val spread = ((cursor * 37) % 100) / 100f - 0.5f
        slot.active = true
        slot.x = x
        slot.y = y + spread * 8f
        slot.vx = dir * (28f + (cursor % 3) * 14f)
        slot.vy = -18f + spread * 34f
        slot.birthNanos = nowNanos
        slot.size = 3.2f + (cursor % 3) * 1.15f
        slot.rotation = (cursor * 58f) % 360f
        slot.spin = dir * (160f + (cursor % 3) * 70f)
        slot.variant = cursor
    }

    fun resetEmitAnchor() {
        lastEmitX = Float.NaN
    }

    fun tick(nowNanos: Long) {
        frameNanos = nowNanos
        for (slot in slots) {
            if (slot.active && nowNanos - slot.birthNanos >= ParticleLifeNanos) {
                slot.active = false
            }
        }
    }

    fun clear() {
        for (slot in slots) slot.active = false
        lastEmitX = Float.NaN
    }

    fun draw(scope: DrawScope, skin: SliderSkin, nowNanos: Long) {
        if (skin == SliderSkin.LIQUID_GLASS || skin == SliderSkin.FOLLOW_THEME) return
        for (slot in slots) {
            if (!slot.active) continue
            val age = nowNanos - slot.birthNanos
            if (age < 0L || age >= ParticleLifeNanos) continue
            val t = age.toFloat() / ParticleLifeNanos.toFloat()
            val alpha = (1f - t) * (1f - t)
            val px = slot.x + slot.vx * t
            val py = slot.y + slot.vy * t + 14f * t * t
            val rad = slot.size * scope.density * (1f - 0.35f * t)
            val rot = slot.rotation + slot.spin * t
            when (skin) {
                SliderSkin.INK_RIPPLE -> {
                    val center = Offset(px, py)
                    val ripple = slot.size * scope.density * (0.45f + 1.6f * t)
                    val ringStroke = Stroke(width = (1.3f * scope.density * (1f - 0.35f * t)).coerceAtLeast(1f))
                    val innerStroke = Stroke(width = (0.95f * scope.density * (1f - 0.35f * t)).coerceAtLeast(0.8f))
                    scope.drawCircle(Jade.copy(alpha = alpha * 0.68f), ripple, center, style = ringStroke)
                    scope.drawCircle(Mint.copy(alpha = alpha * 0.50f), ripple * 0.65f, center, style = innerStroke)
                }
                SliderSkin.JELLY_GLOW -> scope.drawBubble(Offset(px, py), rad, slot.variant, alpha)
                SliderSkin.FILM_REEL -> scope.drawFilmDust(Offset(px, py), rad * 0.68f, alpha)
                SliderSkin.SAKURA_PINWHEEL -> {
                    val color = if (slot.variant % 2 == 0) Color(0xFFFFA6D6) else Color(0xFFFFDAE9)
                    scope.rotate(rot, Offset(px, py)) {
                        drawSakuraPetal(Offset(px, py), rad * 1.35f, color.copy(alpha = alpha * 0.92f))
                    }
                }
                SliderSkin.NEKO_EARS -> {
                    val color = if (slot.variant % 2 == 0) Color(0xFFFFE08A) else Color(0xFFFFB2D9)
                    scope.drawSparkleStar(Offset(px, py), rad * 1.2f, color.copy(alpha = alpha * 0.95f))
                }
                SliderSkin.STAR_COMET -> {
                    val color = if (slot.variant % 2 == 0) Color(0xFF4BF5D3) else Color(0xFFFFFFFF)
                    scope.drawSparkleStar(Offset(px, py), rad * 1.3f, color.copy(alpha = alpha * 0.95f))
                }
                SliderSkin.CYBER_PRISM -> {
                    val color = if (slot.variant % 2 == 0) Color(0xFF3BF5FF) else Color(0xFFFF4FD8)
                    scope.rotate(rot, Offset(px, py)) {
                        drawCyberDiamond(Offset(px, py), rad * 1.15f, color.copy(alpha = alpha * 0.95f))
                    }
                }
                else -> Unit
            }
        }
    }

    private companion object {
        const val ParticleLifeNanos = 250_000_000L
    }
}

@Composable
internal fun rememberSliderTrailState(
    skin: SliderSkin,
    tracking: Boolean,
    reducedMotion: Boolean,
): SliderTrailState {
    val state = remember { SliderTrailState() }
    LaunchedEffect(skin, tracking, reducedMotion) {
        if (reducedMotion || skin == SliderSkin.LIQUID_GLASS || skin == SliderSkin.FOLLOW_THEME) {
            state.clear()
            return@LaunchedEffect
        }
        if (!tracking) state.resetEmitAnchor()
        while (tracking || state.hasAlive(System.nanoTime())) {
            val now = withFrameNanos { it }
            state.tick(now)
            if (!tracking && !state.hasAlive(now)) break
        }
    }
    return state
}

/** 按滑块皮肤绘制进度已播轨道：支持霓虹/樱花/极光流转光带与按压发光层。 */
internal fun DrawScope.drawSkinnedPlayedTrack(
    skin: SliderSkin,
    startX: Float,
    endX: Float,
    trackY: Float,
    strokeWidth: Float,
    fallbackColor: Color,
    pressProgress: Float,
    flowPhase: Float = 0f,
) {
    val minX = minOf(startX, endX)
    val maxX = maxOf(startX, endX)
    val span = (maxX - minX).coerceAtLeast(1f)
    val waveCenter = minX + span * ((flowPhase * 1.4f) % 1.4f - 0.2f)
    val waveHalf = (span * 0.28f).coerceAtLeast(28f * density)
    when (skin) {
        SliderSkin.SAKURA_PINWHEEL -> {
            val brush = Brush.horizontalGradient(
                colors = listOf(Color(0xFFFF66A6), Color(0xFFFFA5D4), Color(0xFFFFE5F1)),
                startX = minX,
                endX = minX + span,
            )
            drawLine(Color(0xFFFF8EC7).copy(alpha = 0.16f + 0.26f * pressProgress), Offset(startX, trackY), Offset(endX, trackY), strokeWidth * 2.15f, StrokeCap.Round)
            drawLine(brush, Offset(startX, trackY), Offset(endX, trackY), strokeWidth, StrokeCap.Round)
            drawFlowSheen(startX, endX, trackY, strokeWidth, waveCenter, waveHalf, Color(0xFFFFFFFF).copy(alpha = 0.62f))
        }
        SliderSkin.NEKO_EARS -> {
            val brush = Brush.horizontalGradient(
                colors = listOf(Color(0xFF9C84FF), Color(0xFFFFD87D), Color(0xFF7AF2CA)),
                startX = minX,
                endX = minX + span,
            )
            drawLine(Color(0xFFFFE08A).copy(alpha = 0.15f + 0.24f * pressProgress), Offset(startX, trackY), Offset(endX, trackY), strokeWidth * 2.1f, StrokeCap.Round)
            drawLine(brush, Offset(startX, trackY), Offset(endX, trackY), strokeWidth, StrokeCap.Round)
            drawFlowSheen(startX, endX, trackY, strokeWidth, waveCenter, waveHalf, Color(0xFFFFF8D6).copy(alpha = 0.65f))
        }
        SliderSkin.STAR_COMET -> {
            val brush = Brush.horizontalGradient(
                colors = listOf(Color(0xFF47B3FF), Color(0xFF4BF5D3), Color(0xFFF6FFFF)),
                startX = minX,
                endX = minX + span,
            )
            drawLine(Color(0xFF4BF5D3).copy(alpha = 0.18f + 0.28f * pressProgress), Offset(startX, trackY), Offset(endX, trackY), strokeWidth * 2.25f, StrokeCap.Round)
            drawLine(brush, Offset(startX, trackY), Offset(endX, trackY), strokeWidth, StrokeCap.Round)
            drawFlowSheen(startX, endX, trackY, strokeWidth, waveCenter, waveHalf, Color.White.copy(alpha = 0.72f))
        }
        SliderSkin.CYBER_PRISM -> {
            val brush = Brush.horizontalGradient(
                colors = listOf(Color(0xFF3BF5FF), Color(0xFF8B62FF), Color(0xFFFF4FD8)),
                startX = minX,
                endX = minX + span,
            )
            drawLine(Color(0xFF3BF5FF).copy(alpha = 0.24f + 0.24f * pressProgress), Offset(startX, trackY), Offset(endX, trackY), strokeWidth * 2.3f, StrokeCap.Round)
            drawLine(brush, Offset(startX, trackY), Offset(endX, trackY), strokeWidth, StrokeCap.Round)
            drawFlowSheen(startX, endX, trackY, strokeWidth, waveCenter, waveHalf, Color(0xFFB5FFFF).copy(alpha = 0.75f))
        }
        SliderSkin.INK_RIPPLE, SliderSkin.JELLY_GLOW, SliderSkin.FILM_REEL -> {
            val colors = when (skin) {
                SliderSkin.INK_RIPPLE -> JadeTrack
                SliderSkin.JELLY_GLOW -> JellyTrack
                else -> FilmTrack
            }
            val start = Offset(startX, trackY)
            val end = Offset(endX, trackY)
            val glow = if (skin == SliderSkin.JELLY_GLOW) SeaCyan else colors[1]
            drawLine(glow.copy(alpha = 0.16f + 0.2f * pressProgress), start, end, strokeWidth * 2.2f, StrokeCap.Round)
            drawLine(Brush.horizontalGradient(colors, minX, minX + span), start, end, strokeWidth, StrokeCap.Round)
            drawFlowSheen(startX, endX, trackY, strokeWidth, waveCenter, waveHalf, colors.last().copy(alpha = 0.62f))
        }
        else -> {
            drawLine(fallbackColor, Offset(startX, trackY), Offset(endX, trackY), strokeWidth, StrokeCap.Round)
            if (span > 16f * density) {
                drawFlowSheen(startX, endX, trackY, strokeWidth, waveCenter, waveHalf, Color.White.copy(alpha = 0.42f + 0.20f * pressProgress))
            }
        }
    }
}

private fun DrawScope.drawFlowSheen(
    startX: Float,
    endX: Float,
    trackY: Float,
    strokeWidth: Float,
    waveCenter: Float,
    waveHalf: Float,
    sheenColor: Color,
) {
    val minX = minOf(startX, endX)
    val maxX = maxOf(startX, endX)
    if (maxX - minX < 8f) return
    val segStart = (waveCenter - waveHalf).coerceIn(minX, maxX)
    val segEnd = (waveCenter + waveHalf).coerceIn(minX, maxX)
    if (segEnd - segStart < 3f) return
    val sheenBrush = Brush.horizontalGradient(
        colors = listOf(Color.Transparent, sheenColor, Color.Transparent),
        startX = waveCenter - waveHalf,
        endX = waveCenter + waveHalf,
    )
    drawLine(sheenBrush, Offset(segStart, trackY), Offset(segEnd, trackY), strokeWidth * 0.92f, StrokeCap.Round)
}

/** 进度条常驻流转微粒子：沿已播轨缓缓流向滑块并在滑块周边轻盈环绕闪烁（零分配）。 */
internal fun DrawScope.drawSliderFlowParticles(
    skin: SliderSkin,
    startX: Float,
    endX: Float,
    trackY: Float,
    thumbX: Float,
    flowSeconds: Float,
    accentColor: Color,
) {
    val span = abs(endX - startX)
    val dir = if (endX >= startX) 1f else -1f
    // 1. 沿已播轨向前流淌的 3 颗轻柔能量/花瓣/星尘粒
    if (span > 24f * density) {
        for (i in 0 until 3) {
            val t = ((flowSeconds * (0.34f + i * 0.07f) + i * 0.33f) % 1f)
            val px = startX + dir * span * t
            val py = trackY + sin(flowSeconds * 3.1f + i * 2.1f) * (3.2f * density)
            val edgeFade = sin(t * PI).toFloat().coerceIn(0f, 1f)
            val r = (2.2f + (i % 2) * 0.85f) * density
            when (skin) {
                SliderSkin.SAKURA_PINWHEEL -> rotate(flowSeconds * 90f + i * 70f, Offset(px, py)) {
                    drawSakuraPetal(Offset(px, py), r * 1.2f, Color(0xFFFFC2E2).copy(alpha = 0.78f * edgeFade))
                }
                SliderSkin.NEKO_EARS -> drawSparkleStar(Offset(px, py), r * 1.25f, (if (i % 2 == 0) Color(0xFFFFE599) else Color(0xFF7AF2CA)).copy(alpha = 0.85f * edgeFade))
                SliderSkin.STAR_COMET -> drawSparkleStar(Offset(px, py), r * 1.3f, (if (i % 2 == 0) Color(0xFF4BF5D3) else Color.White).copy(alpha = 0.88f * edgeFade))
                SliderSkin.CYBER_PRISM -> rotate(45f + flowSeconds * 120f, Offset(px, py)) {
                    drawCyberDiamond(Offset(px, py), r * 1.1f, (if (i % 2 == 0) Color(0xFF3BF5FF) else Color(0xFFFF4FD8)).copy(alpha = 0.88f * edgeFade))
                }
                SliderSkin.INK_RIPPLE -> drawDew(Offset(px, py), r, edgeFade)
                SliderSkin.JELLY_GLOW -> drawBubble(Offset(px, py), r, i, edgeFade)
                SliderSkin.FILM_REEL -> drawFilmDust(Offset(px, py), r, edgeFade)
                else -> drawCircle(accentColor.copy(alpha = 0.60f * edgeFade), r * 0.75f, Offset(px, py))
            }
        }
    }
    // 2. 滑块周身环绕轻闪的 2 颗伴星微尘
    if (skin != SliderSkin.LIQUID_GLASS) {
        val orbitR = 13.5f * density
        for (k in 0 until 2) {
            val angle = flowSeconds * (1.55f + k * 0.45f) + k * PI.toFloat()
            val ox = thumbX + cos(angle) * orbitR
            val oy = trackY + sin(angle) * (orbitR * 0.62f)
            val twinkle = 0.45f + 0.55f * (0.5f + 0.5f * sin(flowSeconds * 4.2f + k * 2.4f))
            val r = (2.1f + k * 0.5f) * density
            val color = when (skin) {
                SliderSkin.SAKURA_PINWHEEL -> if (k == 0) Color(0xFFFFB2DC) else Color(0xFFFFF0F7)
                SliderSkin.NEKO_EARS -> if (k == 0) Color(0xFFFFE08A) else Color(0xFFFFA9D4)
                SliderSkin.STAR_COMET -> if (k == 0) Color(0xFF4BF5D3) else Color(0xFFFFE58F)
                SliderSkin.CYBER_PRISM -> if (k == 0) Color(0xFF3BF5FF) else Color(0xFFFF4FD8)
                else -> accentColor
            }
            val center = Offset(ox, oy)
            when (skin) {
                SliderSkin.INK_RIPPLE -> drawDew(center, r, twinkle)
                SliderSkin.JELLY_GLOW -> drawBubble(center, r, k, twinkle)
                SliderSkin.FILM_REEL -> drawFilmDust(center, r, twinkle)
                else -> drawSparkleStar(center, r * 1.25f, color.copy(alpha = 0.78f * twinkle))
            }
        }
    }
}

/** 绘制二次元动画滑块本体：优先使用精绘透明背景挂件贴纸，叠加速度倾角/旋转与主题光晕。 */
internal fun DrawScope.drawAnimatedSliderThumb(
    skin: SliderSkin,
    center: Offset,
    baseRadius: Float,
    fraction: Float,
    pressProgress: Float,
    velocity: Float,
    reducedMotion: Boolean,
    sprite: ImageBitmap? = null,
) {
    val radius = baseRadius * (1f + 0.34f * pressProgress)
    val skinAngle = when {
        reducedMotion -> 0f
        skin == SliderSkin.INK_RIPPLE -> (-velocity * 5.5f).coerceIn(-12f, 12f)
        skin == SliderSkin.JELLY_GLOW -> (-velocity * 9f).coerceIn(-18f, 18f)
        skin == SliderSkin.FILM_REEL -> fraction * 720f + (velocity * 18f).coerceIn(-40f, 40f)
        else -> 0f
    }
    if (pressProgress > 0.05f && (skin == SliderSkin.INK_RIPPLE || skin == SliderSkin.JELLY_GLOW)) {
        val ink = skin == SliderSkin.INK_RIPPLE
        drawCircle(
            (if (ink) Jade else SeaCyan).copy(alpha = 0.42f * pressProgress),
            radius * (1.18f + 0.23f * pressProgress),
            center,
            style = Stroke(width = 1.35f * density),
        )
        drawCircle(
            (if (ink) Mint else Opal).copy(alpha = 0.26f * pressProgress),
            radius * (1.32f + 0.38f * pressProgress),
            center,
            style = Stroke(width = 0.95f * density),
        )
    }
    if (sprite != null && skin != SliderSkin.LIQUID_GLASS && skin != SliderSkin.FOLLOW_THEME) {
        val haloColor = when (skin) {
            SliderSkin.SAKURA_PINWHEEL -> Color(0xFFFF9BD0)
            SliderSkin.NEKO_EARS -> Color(0xFFFFE08A)
            SliderSkin.STAR_COMET -> Color(0xFF4BF5D3)
            SliderSkin.CYBER_PRISM -> Color(0xFFFF4FD8)
            SliderSkin.INK_RIPPLE -> Jade
            SliderSkin.JELLY_GLOW -> SeaCyan
            SliderSkin.FILM_REEL -> Amber
            else -> Color.White
        }
        val haloRadius = radius * 1.75f
        drawCircle(
            Brush.radialGradient(
                listOf(haloColor.copy(alpha = 0.36f + 0.28f * pressProgress), Color.Transparent),
                center,
                haloRadius,
            ),
            haloRadius,
            center,
        )
        val angle = when {
            reducedMotion -> 0f
            skin == SliderSkin.SAKURA_PINWHEEL -> fraction * 540f + (velocity * 14f).coerceIn(-28f, 28f)
            skin == SliderSkin.NEKO_EARS -> (-velocity * 8.5f).coerceIn(-18f, 18f)
            skin == SliderSkin.STAR_COMET -> (-velocity * 6.5f).coerceIn(-15f, 15f)
            skin == SliderSkin.CYBER_PRISM -> (-velocity * 9.5f).coerceIn(-20f, 20f)
            else -> skinAngle
        }
        val spriteSizePx = (radius * 2.55f).roundToInt().coerceAtLeast(16)
        val half = spriteSizePx / 2
        rotate(angle, center) {
            drawImage(
                image = sprite,
                dstOffset = IntOffset(center.x.roundToInt() - half, center.y.roundToInt() - half),
                dstSize = IntSize(spriteSizePx, spriteSizePx),
                filterQuality = FilterQuality.High,
            )
        }
        return
    }
    when (skin) {
        SliderSkin.INK_RIPPLE, SliderSkin.JELLY_GLOW, SliderSkin.FILM_REEL -> rotate(skinAngle, center) {
            drawCreativeEmblem(skin, center, radius)
        }
        SliderSkin.SAKURA_PINWHEEL -> {
            val spin = if (reducedMotion) 0f else fraction * 540f + (velocity * 12f).coerceIn(-24f, 24f)
            // 柔和樱花光晕
            drawCircle(Color(0xFFFF9BD0).copy(alpha = 0.28f + 0.24f * pressProgress), radius * 1.52f, center)
            rotate(spin, center) {
                for (i in 0 until 5) {
                    rotate(i * 72f, center) {
                        val petalCenter = Offset(center.x, center.y - radius * 0.50f)
                        drawSakuraPetal(petalCenter, radius * 0.64f, Color(0xFFFFB2DC))
                        drawSakuraPetal(petalCenter, radius * 0.42f, Color(0xFFFFEEF7))
                    }
                }
                drawCircle(Color(0xFFFFE57F), radius * 0.25f, center)
                drawCircle(Color.White, radius * 0.12f, center)
            }
        }
        SliderSkin.NEKO_EARS -> {
            val tilt = if (reducedMotion) 0f else (-velocity * 7.5f).coerceIn(-16f, 16f)
            val earLift = radius * 0.16f * pressProgress
            drawCircle(Color(0xFFFFE08A).copy(alpha = 0.22f + 0.24f * pressProgress), radius * 1.48f, center)
            rotate(tilt, center) {
                val headColor = Color(0xFFFFFCF6)
                val outlineColor = Color(0xFF2D254C)
                val pinkInner = Color(0xFFFF9EC9)
                // 左猫耳 & 右猫耳（按住时竖耳上提）
                val leftEar = Path().apply {
                    moveTo(center.x - radius * 0.80f, center.y - radius * 0.15f)
                    lineTo(center.x - radius * 0.72f, center.y - radius * 1.12f - earLift)
                    lineTo(center.x - radius * 0.12f, center.y - radius * 0.66f)
                    close()
                }
                val rightEar = Path().apply {
                    moveTo(center.x + radius * 0.80f, center.y - radius * 0.15f)
                    lineTo(center.x + radius * 0.72f, center.y - radius * 1.12f - earLift)
                    lineTo(center.x + radius * 0.12f, center.y - radius * 0.66f)
                    close()
                }
                drawPath(leftEar, headColor)
                drawPath(rightEar, headColor)
                drawPath(leftEar, outlineColor, style = Stroke(width = 1.4f * density, join = StrokeJoin.Round))
                drawPath(rightEar, outlineColor, style = Stroke(width = 1.4f * density, join = StrokeJoin.Round))
                // 粉色内耳
                val leftInner = Path().apply {
                    moveTo(center.x - radius * 0.64f, center.y - radius * 0.34f)
                    lineTo(center.x - radius * 0.60f, center.y - radius * 0.86f - earLift * 0.75f)
                    lineTo(center.x - radius * 0.28f, center.y - radius * 0.60f)
                    close()
                }
                val rightInner = Path().apply {
                    moveTo(center.x + radius * 0.64f, center.y - radius * 0.34f)
                    lineTo(center.x + radius * 0.60f, center.y - radius * 0.86f - earLift * 0.75f)
                    lineTo(center.x + radius * 0.28f, center.y - radius * 0.60f)
                    close()
                }
                drawPath(leftInner, pinkInner)
                drawPath(rightInner, pinkInner)
                // 圆润猫脸
                drawCircle(headColor, radius * 0.88f, Offset(center.x, center.y + radius * 0.06f))
                drawCircle(outlineColor, radius * 0.88f, Offset(center.x, center.y + radius * 0.06f), style = Stroke(width = 1.4f * density))
                // 闪亮豆豆眼与腮红
                val eyeY = center.y + radius * 0.04f
                val eyeOffset = radius * 0.32f
                drawCircle(outlineColor, radius * 0.13f, Offset(center.x - eyeOffset, eyeY))
                drawCircle(outlineColor, radius * 0.13f, Offset(center.x + eyeOffset, eyeY))
                drawCircle(Color.White, radius * 0.05f, Offset(center.x - eyeOffset + radius * 0.04f, eyeY - radius * 0.04f))
                drawCircle(Color.White, radius * 0.05f, Offset(center.x + eyeOffset + radius * 0.04f, eyeY - radius * 0.04f))
                drawCircle(pinkInner.copy(alpha = 0.65f), radius * 0.14f, Offset(center.x - radius * 0.52f, eyeY + radius * 0.20f))
                drawCircle(pinkInner.copy(alpha = 0.65f), radius * 0.14f, Offset(center.x + radius * 0.52f, eyeY + radius * 0.20f))
                // 迷你小猫嘴 ω
                val mouth = Path().apply {
                    moveTo(center.x - radius * 0.16f, eyeY + radius * 0.22f)
                    quadraticTo(center.x - radius * 0.08f, eyeY + radius * 0.34f, center.x, eyeY + radius * 0.24f)
                    quadraticTo(center.x + radius * 0.08f, eyeY + radius * 0.34f, center.x + radius * 0.16f, eyeY + radius * 0.22f)
                }
                drawPath(mouth, outlineColor, style = Stroke(width = 1.2f * density, cap = StrokeCap.Round))
            }
        }
        SliderSkin.STAR_COMET -> {
            val spin = if (reducedMotion) 0f else fraction * 360f + (velocity * 9f).coerceIn(-20f, 20f)
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFF4BF5D3).copy(alpha = 0.45f + 0.25f * pressProgress), Color.Transparent),
                    center,
                    radius * 1.85f,
                ),
                radius * 1.85f,
                center,
            )
            // 星轨外环
            drawCircle(Color.White.copy(alpha = 0.55f), radius * 0.96f, center, style = Stroke(width = 1.25f * density))
            rotate(spin, center) {
                drawSparkleStar(center, radius * 1.12f, Color(0xFF4BF5D3))
                drawSparkleStar(center, radius * 0.72f, Color.White)
            }
        }
        SliderSkin.CYBER_PRISM -> {
            val spin = if (reducedMotion) 0f else (velocity * 14f).coerceIn(-35f, 35f) + fraction * 180f
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFFFF4FD8).copy(alpha = 0.40f + 0.28f * pressProgress), Color.Transparent),
                    center,
                    radius * 1.85f,
                ),
                radius * 1.85f,
                center,
            )
            rotate(spin, center) {
                val outer = Path().apply {
                    moveTo(center.x, center.y - radius * 1.10f)
                    lineTo(center.x + radius * 0.92f, center.y)
                    lineTo(center.x, center.y + radius * 1.10f)
                    lineTo(center.x - radius * 0.92f, center.y)
                    close()
                }
                drawPath(
                    outer,
                    Brush.linearGradient(
                        listOf(Color(0xFF3BF5FF), Color(0xFF8B62FF), Color(0xFFFF4FD8)),
                        Offset(center.x - radius, center.y - radius),
                        Offset(center.x + radius, center.y + radius),
                    ),
                )
                drawPath(outer, Color.White.copy(alpha = 0.92f), style = Stroke(width = 1.5f * density, join = StrokeJoin.Round))
            }
            // 中心高能闪电切口（始终正立辨识）
            val bolt = Path().apply {
                moveTo(center.x + radius * 0.08f, center.y - radius * 0.52f)
                lineTo(center.x - radius * 0.30f, center.y + radius * 0.06f)
                lineTo(center.x + radius * 0.04f, center.y + radius * 0.06f)
                lineTo(center.x - radius * 0.12f, center.y + radius * 0.54f)
                lineTo(center.x + radius * 0.32f, center.y - radius * 0.08f)
                lineTo(center.x - radius * 0.02f, center.y - radius * 0.08f)
                close()
            }
            drawPath(bolt, Color.White)
        }
        else -> Unit
    }
}

/** 供 MoyingSwitch 滑钮内部绘制迷你主题联动徽标，轻巧克制不抢开关状态。 */
internal fun DrawScope.drawSwitchSkinEmblem(skin: SliderSkin, tint: Color) {
    if (skin == SliderSkin.LIQUID_GLASS || skin == SliderSkin.FOLLOW_THEME) return
    val center = Offset(size.width * 0.5f, size.height * 0.5f)
    val r = size.minDimension * 0.28f
    when (skin) {
        SliderSkin.INK_RIPPLE -> {
            // 迷你翡翠玉璧圆环（尊重开关 ON/OFF 语义色）
            drawCircle(tint, r * 0.80f, center, style = Stroke(width = r * 0.42f))
            drawCircle(tint.copy(alpha = tint.alpha * 0.55f), r * 0.26f, center, style = Stroke(width = r * 0.14f))
        }
        SliderSkin.JELLY_GLOW -> {
            // 迷你海月水母伞盖与三缕短须
            drawArc(tint, 180f, 180f, true, Offset(center.x - r * 0.92f, center.y - r * 0.86f), Size(r * 1.84f, r * 1.56f))
            val tendrilStroke = Stroke(width = (r * 0.17f).coerceAtLeast(1f), cap = StrokeCap.Round)
            for (i in -1..1) {
                val tx = center.x + i * r * 0.44f
                val ty = center.y + r * 0.04f
                drawLine(tint.copy(alpha = tint.alpha * 0.82f), Offset(tx, ty), Offset(tx + i * r * 0.08f, ty + r * 0.78f), tendrilStroke.width, StrokeCap.Round)
            }
        }
        SliderSkin.FILM_REEL -> {
            // 迷你三孔电影胶盘
            drawCircle(tint, r * 0.88f, center, style = Stroke(width = (r * 0.22f).coerceAtLeast(1f)))
            repeat(3) { i ->
                val a = (i * 120.0 - 90.0) * PI / 180.0
                drawCircle(tint, r * 0.20f, Offset(center.x + (cos(a) * r * 0.46f).toFloat(), center.y + (sin(a) * r * 0.46f).toFloat()))
            }
            drawCircle(tint.copy(alpha = tint.alpha * 0.72f), r * 0.16f, center)
        }
        SliderSkin.SAKURA_PINWHEEL -> {
            for (i in 0 until 5) {
                rotate(i * 72f, center) {
                    drawSakuraPetal(Offset(center.x, center.y - r * 0.52f), r * 0.65f, tint)
                }
            }
        }
        SliderSkin.NEKO_EARS -> {
            // 迷你猫爪肉垫
            drawCircle(tint, r * 0.52f, Offset(center.x, center.y + r * 0.26f))
            drawCircle(tint, r * 0.24f, Offset(center.x - r * 0.56f, center.y - r * 0.26f))
            drawCircle(tint, r * 0.24f, Offset(center.x, center.y - r * 0.52f))
            drawCircle(tint, r * 0.24f, Offset(center.x + r * 0.56f, center.y - r * 0.26f))
        }
        SliderSkin.STAR_COMET -> drawSparkleStar(center, r * 1.15f, tint)
        SliderSkin.CYBER_PRISM -> {
            val bolt = Path().apply {
                moveTo(center.x + r * 0.15f, center.y - r * 0.95f)
                lineTo(center.x - r * 0.55f, center.y + r * 0.10f)
                lineTo(center.x + r * 0.08f, center.y + r * 0.10f)
                lineTo(center.x - r * 0.18f, center.y + r * 0.95f)
                lineTo(center.x + r * 0.58f, center.y - r * 0.12f)
                lineTo(center.x - r * 0.05f, center.y - r * 0.12f)
                close()
            }
            drawPath(bolt, tint)
        }
        else -> Unit
    }
}

private val Jade = Color(0xFF4CE0B3)
private val Mint = Color(0xFFA7F3DC)
private val SeaCyan = Color(0xFF3EE7FF)
private val Opal = Color(0xFFC07DFF)
private val Amber = Color(0xFFF2A65A)
private val Gold = Color(0xFFFFE2B0)
private val JadeTrack = listOf(Color(0xFF167B65), Jade, Color(0xFFD9F7EC))
private val JellyTrack = listOf(SeaCyan, Color(0xFF8C7BFF), Color(0xFFE6B8FF))
private val FilmTrack = listOf(Color(0xFFB85228), Amber, Gold)

private val JadePolish = Brush.linearGradient(JadeTrack, Offset(-0.7f, 0.6f), Offset(0.7f, -0.6f))
private val BrushedGold = Brush.linearGradient(
    listOf(Amber, Gold, Color(0xFFAE6E37), Gold, Amber), Offset(-0.85f, -0.65f), Offset(0.85f, 0.65f),
)

private fun DrawScope.drawDew(center: Offset, r: Float, alpha: Float) {
    drawCircle(Jade.copy(alpha = alpha * 0.65f), r, center)
    drawCircle(Mint.copy(alpha = alpha), r * 0.38f, center - Offset(r * 0.24f, r * 0.24f))
}

private fun DrawScope.drawBubble(center: Offset, r: Float, index: Int, alpha: Float) {
    val color = if (index % 2 == 0) SeaCyan else Opal
    drawCircle(color.copy(alpha = alpha * 0.18f), r, center)
    drawCircle(color.copy(alpha = alpha * 0.76f), r, center, style = Stroke(width = (1.05f * density).coerceAtLeast(1f)))
    drawCircle(Color.White.copy(alpha = alpha * 0.85f), r * 0.20f, center - Offset(r * 0.30f, r * 0.34f))
}

private fun DrawScope.drawFilmDust(center: Offset, r: Float, alpha: Float) {
    drawCircle(Amber.copy(alpha = alpha * 0.22f), r, center)
    drawCircle(Gold.copy(alpha = alpha * 0.75f), r * 0.46f, center)
}

// 统一在单位圆内绘制，开关徽标与缺失贴图时的滑块共用细节。
private fun DrawScope.drawCreativeEmblem(skin: SliderSkin, center: Offset, radius: Float) {
    withTransform({
        translate(center.x, center.y)
        scale(radius, radius, Offset.Zero)
    }) {
        when (skin) {
            SliderSkin.INK_RIPPLE -> {
                drawCircle(Color(0xFF167B65), 0.72f, Offset.Zero, style = JadeRim)
                drawCircle(JadePolish, 0.74f, Offset.Zero, style = JadeBand)
                drawArc(Mint, 195f, 116f, false, Offset(-0.82f, -0.82f), Size(1.64f, 1.64f), style = FineRim)
                drawCircle(Mint, 0.48f, Offset.Zero, style = FineRim)
            }
            SliderSkin.JELLY_GLOW -> {
                for (i in -1..1) {
                    withTransform({ translate(i * 0.44f, if (i == 0) 0f else -0.13f) }) {
                        drawPath(JellyTendril, if (i == 0) SeaCyan else Opal, style = TendrilStroke)
                    }
                }
                drawArc(SeaCyan, 180f, 180f, true, Offset(-0.92f, -0.9f), Size(1.84f, 1.8f))
                drawOval(Opal, Offset(-0.91f, -0.18f), Size(1.82f, 0.36f))
                drawOval(Color.White.copy(alpha = 0.8f), Offset(-0.48f, -0.59f), Size(0.44f, 0.17f))
            }
            SliderSkin.FILM_REEL -> {
                drawCircle(Gold, 1f, Offset.Zero)
                drawCircle(BrushedGold, 0.91f, Offset.Zero)
                drawCircle(Gold, 0.80f, Offset.Zero, style = FineRim)
                repeat(3) { i ->
                    rotate(i * 120f, Offset.Zero) {
                        drawCircle(Gold, 0.29f, Offset(0f, -0.53f))
                        drawCircle(Color(0xFF453329), 0.23f, Offset(0f, -0.54f))
                    }
                }
                drawCircle(Color(0xFF965021), 0.22f, Offset.Zero)
                drawCircle(Gold, 0.13f, Offset.Zero)
            }
            else -> Unit
        }
    }
}

private val JadeRim = Stroke(0.54f)
private val JadeBand = Stroke(0.30f)
private val FineRim = Stroke(0.065f)
private val TendrilStroke = Stroke(0.10f, cap = StrokeCap.Round)
private val JellyTendril by lazy {
    Path().apply {
        moveTo(0f, 0f)
        cubicTo(0.30f, 0.34f, -0.29f, 0.63f, 0.06f, 0.98f)
    }
}

internal fun DrawScope.drawSakuraPetal(center: Offset, radius: Float, color: Color) {
    val path = Path().apply {
        moveTo(center.x, center.y + radius * 0.72f)
        cubicTo(
            center.x - radius * 0.92f, center.y + radius * 0.25f,
            center.x - radius * 0.78f, center.y - radius * 0.78f,
            center.x - radius * 0.16f, center.y - radius * 0.84f,
        )
        lineTo(center.x, center.y - radius * 0.52f)
        lineTo(center.x + radius * 0.16f, center.y - radius * 0.84f)
        cubicTo(
            center.x + radius * 0.78f, center.y - radius * 0.78f,
            center.x + radius * 0.92f, center.y + radius * 0.25f,
            center.x, center.y + radius * 0.72f,
        )
        close()
    }
    drawPath(path, color)
}

internal fun DrawScope.drawSparkleStar(center: Offset, radius: Float, color: Color) {
    val inner = radius * 0.28f
    val path = Path().apply {
        for (i in 0 until 8) {
            val angle = (i * 45.0) * PI / 180.0
            val r = if (i % 2 == 0) radius else inner
            val x = center.x + (cos(angle) * r).toFloat()
            val y = center.y + (sin(angle) * r).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawCyberDiamond(center: Offset, radius: Float, color: Color) {
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        lineTo(center.x + radius * 0.72f, center.y)
        lineTo(center.x, center.y + radius)
        lineTo(center.x - radius * 0.72f, center.y)
        close()
    }
    drawPath(path, color)
}

// 竹叶使用单位坐标缓存几何，每帧只更新位移、旋转与缩放。
private val BambooLeaf by lazy {
    Path().apply {
        moveTo(-1f, 0.18f)
        cubicTo(-0.56f, -0.20f, 0.18f, -0.27f, 1f, -0.12f)
        cubicTo(0.36f, -0.04f, -0.22f, 0.32f, -1f, 0.18f)
        close()
    }
}

private val AuroraEmerald = Color(0xFF4AF2A1)
private val AuroraCyan = Color(0xFF46C9FF)
private val AuroraViolet = Color(0xFF9D7AFF)

/** 页面与设置缩略卡共用的动态背景。 */
internal fun DrawScope.drawDynamicLightBackdrop(
    motif: AmbientMotif,
    elapsedSeconds: Float,
    isDark: Boolean,
    accent: Color,
    accentSurface: Color,
) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val maxD = size.maxDimension
    when (motif) {
        AmbientMotif.FILM_GRAIN_LIGHT -> {
            // 暗房 35mm 胶片氛围：右侧琥珀漏光 + 左下酒红暗角晕影 + 缓慢拂过的暖金放映机斜向光幕（全像素坐标无畸变）。
            val leakAlpha = (if (isDark) 0.34f else 0.20f) * (0.86f + 0.14f * sin(elapsedSeconds * 0.42f))
            val wineAlpha = if (isDark) 0.26f else 0.15f
            val leakCenter = Offset(w * 1.04f, h * (0.30f + 0.07f * sin(elapsedSeconds * 0.30f)))
            val leakRadius = maxD * 0.64f
            drawCircle(
                Brush.radialGradient(
                    0f to Amber.copy(alpha = leakAlpha),
                    0.48f to Color(0xFFD96B38).copy(alpha = leakAlpha * 0.45f),
                    1f to Color.Transparent,
                    center = leakCenter,
                    radius = leakRadius,
                ),
                leakRadius,
                leakCenter,
            )
            val wineCenter = Offset(w * 0.06f, h * (0.86f + 0.05f * cos(elapsedSeconds * 0.24f)))
            val wineRadius = maxD * 0.58f
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0xFFB84354).copy(alpha = wineAlpha), Color.Transparent),
                    wineCenter,
                    wineRadius,
                ),
                wineRadius,
                wineCenter,
            )
            val warmGlowCenter = Offset(w * (0.28f + 0.10f * sin(elapsedSeconds * 0.18f)), h * 0.18f)
            val warmGlowRadius = maxD * 0.52f
            drawCircle(
                Brush.radialGradient(
                    listOf(accentSurface.copy(alpha = if (isDark) 0.40f else 0.24f), Color.Transparent),
                    warmGlowCenter,
                    warmGlowRadius,
                ),
                warmGlowRadius,
                warmGlowCenter,
            )
            val sweep = 0.28f * sin(elapsedSeconds * 0.18f)
            drawRect(
                Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        Gold.copy(alpha = if (isDark) 0.08f else 0.11f),
                        Amber.copy(alpha = if (isDark) 0.05f else 0.06f),
                        Color.Transparent,
                    ),
                    start = Offset(w * (0.08f + sweep), 0f),
                    end = Offset(w * (0.86f + sweep), h),
                ),
            )
        }
        AmbientMotif.AURORA_RIBBON -> {
            // 琉璃极光：全羽化双层波浪极光绸带（零硬边裁剪）+ 柔和极地天际微光。
            val strength = if (isDark) 0.28f else 0.18f
            val horizonCenter = Offset(w * 0.50f, h * 0.36f)
            val horizonRadius = maxD * 0.72f
            drawCircle(
                Brush.radialGradient(
                    listOf(AuroraCyan.copy(alpha = strength * 0.42f), Color.Transparent),
                    horizonCenter,
                    horizonRadius,
                ),
                horizonRadius,
                horizonCenter,
            )
            // 上层翡翠-冰青极光绸带（7 团重叠羽化光羽沿正弦脊线流动）
            val upperPhase = elapsedSeconds * 0.38f
            val upperRadius = maxD * 0.34f
            for (i in 0 until 7) {
                val u = i / 6f
                val cx = w * (-0.06f + u * 1.12f)
                val cy = h * (0.24f + 0.08f * sin(u * 4.4f + upperPhase) + 0.04f * cos(u * 2.5f - upperPhase * 0.7f))
                val tint = when {
                    i < 3 -> AuroraEmerald
                    i < 5 -> AuroraCyan
                    else -> AuroraViolet
                }
                val pulse = 0.78f + 0.22f * sin(upperPhase * 1.2f + i * 1.1f)
                drawCircle(
                    Brush.radialGradient(
                        0f to tint.copy(alpha = strength * 0.78f * pulse),
                        0.55f to tint.copy(alpha = strength * 0.24f * pulse),
                        1f to Color.Transparent,
                        center = Offset(cx, cy),
                        radius = upperRadius,
                    ),
                    upperRadius,
                    Offset(cx, cy),
                )
            }
            // 下层极光紫-冰青反相绸带
            val lowerPhase = elapsedSeconds * 0.30f + 2.1f
            val lowerRadius = maxD * 0.32f
            for (i in 0 until 6) {
                val u = i / 5f
                val cx = w * (-0.04f + u * 1.08f)
                val cy = h * (0.46f + 0.07f * cos(u * 3.8f - lowerPhase) + 0.03f * sin(u * 2.2f + lowerPhase))
                val tint = if (i % 2 == 0) AuroraViolet else AuroraCyan
                val pulse = 0.76f + 0.24f * cos(lowerPhase + i * 1.3f)
                drawCircle(
                    Brush.radialGradient(
                        0f to tint.copy(alpha = strength * 0.62f * pulse),
                        0.55f to tint.copy(alpha = strength * 0.18f * pulse),
                        1f to Color.Transparent,
                        center = Offset(cx, cy),
                        radius = lowerRadius,
                    ),
                    lowerRadius,
                    Offset(cx, cy),
                )
            }
            // 极地斜向柔光天幕扫影
            val drift = 0.14f * sin(elapsedSeconds * 0.22f)
            drawRect(
                Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        AuroraEmerald.copy(alpha = strength * 0.24f),
                        AuroraCyan.copy(alpha = strength * 0.18f),
                        Color.Transparent,
                    ),
                    start = Offset(w * (0.12f + drift), 0f),
                    end = Offset(w * (0.88f - drift), h * 0.78f),
                ),
            )
        }
        AmbientMotif.CINEMA_LIGHT -> {
            // 3 团柔和呼吸并沿平滑利萨如轨迹流转的影院体积光晕 + 缓慢斜向放映机光束扫影
            val p1 = Offset(w * (0.58f + 0.24f * sin(elapsedSeconds * 0.28f)), h * (0.18f + 0.12f * cos(elapsedSeconds * 0.21f)))
            val p2 = Offset(w * (0.24f + 0.22f * cos(elapsedSeconds * 0.22f + 1.2f)), h * (0.72f + 0.14f * sin(elapsedSeconds * 0.25f)))
            val p3 = Offset(w * (0.78f + 0.16f * sin(elapsedSeconds * 0.19f + 2.4f)), h * (0.54f + 0.18f * cos(elapsedSeconds * 0.17f)))
            val breathe = 0.90f + 0.10f * sin(elapsedSeconds * 0.55f)
            val companion = Color(
                red = (accent.blue * 0.65f + accent.red * 0.35f).coerceIn(0f, 1f),
                green = (accent.red * 0.45f + accent.green * 0.55f).coerceIn(0f, 1f),
                blue = (accent.green * 0.35f + accent.blue * 0.65f).coerceIn(0f, 1f),
            )
            val a1 = (if (isDark) 0.32f else 0.24f) * breathe
            val a2 = if (isDark) 0.30f else 0.22f
            val a3 = if (isDark) 0.22f else 0.18f
            drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = a1), Color.Transparent), p1, maxD * 0.78f), maxD * 0.78f, p1)
            drawCircle(Brush.radialGradient(listOf(companion.copy(alpha = a2), Color.Transparent), p2, maxD * 0.76f), maxD * 0.76f, p2)
            drawCircle(Brush.radialGradient(listOf(accentSurface.copy(alpha = a3 * 1.8f), Color.Transparent), p3, maxD * 0.68f), maxD * 0.68f, p3)
            // 斜向柔光扫影
            val sweep = ((elapsedSeconds * 0.08f) % 1.6f) - 0.3f
            val beamStart = Offset(w * (sweep - 0.35f), 0f)
            val beamEnd = Offset(w * (sweep + 0.55f), h)
            drawRect(
                Brush.linearGradient(
                    colors = listOf(
                        Color.Transparent,
                        accent.copy(alpha = if (isDark) 0.11f else 0.09f),
                        Color.White.copy(alpha = if (isDark) 0.06f else 0.12f),
                        Color.Transparent,
                    ),
                    start = beamStart,
                    end = beamEnd,
                ),
            )
        }
        AmbientMotif.TIME_LIGHT -> {
            // 随时间变化的天空流光带 + 缓慢游弋的晨光/暮光/极光光晕
            val bandShift = 0.08f * sin(elapsedSeconds * 0.24f)
            val warmOrb = Offset(w * (0.74f + 0.18f * cos(elapsedSeconds * 0.20f)), h * (0.20f + 0.10f * sin(elapsedSeconds * 0.27f)))
            val coolOrb = Offset(w * (0.22f + 0.20f * sin(elapsedSeconds * 0.18f + 1.0f)), h * (0.68f + 0.12f * cos(elapsedSeconds * 0.22f)))
            drawRect(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    (0.36f + bandShift).coerceIn(0.15f, 0.65f) to accentSurface.copy(alpha = if (isDark) 0.62f else 0.54f),
                    (0.68f - bandShift).coerceIn(0.45f, 0.88f) to accent.copy(alpha = if (isDark) 0.16f else 0.13f),
                    1f to Color.Transparent,
                ),
            )
            drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = if (isDark) 0.28f else 0.22f), Color.Transparent), warmOrb, maxD * 0.72f), maxD * 0.72f, warmOrb)
            drawCircle(Brush.radialGradient(listOf(accentSurface.copy(alpha = if (isDark) 0.50f else 0.42f), Color.Transparent), coolOrb, maxD * 0.78f), maxD * 0.78f, coolOrb)
            // 柔和天光斜束
            val sway = 0.12f * sin(elapsedSeconds * 0.31f)
            drawRect(
                Brush.linearGradient(
                    colors = listOf(Color.Transparent, Color.White.copy(alpha = if (isDark) 0.06f else 0.14f), Color.Transparent),
                    start = Offset(w * (0.15f + sway), 0f),
                    end = Offset(w * (0.85f + sway), h * 0.85f),
                ),
            )
        }
        AmbientMotif.AURORA_BUBBLES -> {
            val topRight = Offset(w * (0.76f + 0.12f * sin(elapsedSeconds * 0.22f)), h * (0.12f + 0.06f * cos(elapsedSeconds * 0.19f)))
            val bottomLeft = Offset(w * (0.18f + 0.12f * cos(elapsedSeconds * 0.18f)), h * (0.82f + 0.06f * sin(elapsedSeconds * 0.21f)))
            drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = if (isDark) 0.22f else 0.18f), Color.Transparent), topRight, maxD * 0.82f), maxD * 0.82f, topRight)
            drawCircle(Brush.radialGradient(listOf(Color(0xFF62A8FF).copy(alpha = if (isDark) 0.18f else 0.15f), Color.Transparent), bottomLeft, maxD * 0.78f), maxD * 0.78f, bottomLeft)
        }
        AmbientMotif.SUNSET_ORBS -> {
            val topRight = Offset(w * (0.78f + 0.12f * cos(elapsedSeconds * 0.20f)), h * (0.12f + 0.06f * sin(elapsedSeconds * 0.24f)))
            val bottomLeft = Offset(w * (0.16f + 0.12f * sin(elapsedSeconds * 0.19f)), h * (0.82f + 0.06f * cos(elapsedSeconds * 0.22f)))
            drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = if (isDark) 0.22f else 0.18f), Color.Transparent), topRight, maxD * 0.82f), maxD * 0.82f, topRight)
            drawCircle(Brush.radialGradient(listOf(Color(0xFFFF7EB3).copy(alpha = if (isDark) 0.20f else 0.16f), Color.Transparent), bottomLeft, maxD * 0.78f), maxD * 0.78f, bottomLeft)
        }
        else -> Unit
    }
}

/** 轻量级单层背景氛围粒子（最多 8 颗，30Hz 节流，全屏或减弱动画时零绘制）。 */
internal fun DrawScope.drawAmbientMotifParticles(
    motif: AmbientMotif,
    elapsedSeconds: Float,
    isDark: Boolean,
    accent: Color = Color.White,
) {
    if (motif == AmbientMotif.NONE) return
    val width = size.width
    val height = size.height
    if (width <= 0f || height <= 0f) return
    when (motif) {
        AmbientMotif.SAKURA -> {
            val count = 7
            for (i in 0 until count) {
                val seed = i * 1.37f
                val speedY = 0.032f + (i % 3) * 0.009f
                val yFrac = ((elapsedSeconds * speedY + seed * 0.29f) % 1.12f) - 0.06f
                val xBase = ((i * 0.173f + 0.08f) % 0.90f) + 0.05f
                val sway = sin(elapsedSeconds * (0.85f + (i % 3) * 0.25f) + seed) * 22f * density
                val cx = width * xBase + sway
                val cy = height * yFrac
                val r = (5.5f + (i % 3) * 2.1f) * density
                val rot = (elapsedSeconds * (26f + i * 7f) + i * 45f) % 360f
                val alpha = if (isDark) 0.26f else 0.36f
                rotate(rot, Offset(cx, cy)) {
                    drawSakuraPetal(Offset(cx, cy), r, Color(0xFFFFB4DC).copy(alpha = alpha))
                }
            }
        }
        AmbientMotif.CYBER_MOTES -> {
            val count = 7
            for (i in 0 until count) {
                val seed = i * 1.61f
                val speedY = 0.038f + (i % 3) * 0.011f
                val yFrac = 1.06f - ((elapsedSeconds * speedY + seed * 0.31f) % 1.12f)
                val xFrac = ((i * 0.149f + 0.07f) % 0.88f) + 0.06f
                val pulse = 0.55f + 0.45f * sin(elapsedSeconds * 1.9f + seed)
                val cx = width * xFrac
                val cy = height * yFrac
                val color = if (i % 2 == 0) Color(0xFF3BF5FF) else Color(0xFFFF4FD8)
                val alpha = (if (isDark) 0.30f else 0.24f) * pulse
                val r = (4.2f + (i % 3) * 1.8f) * density
                rotate(45f, Offset(cx, cy)) {
                    drawCyberDiamond(Offset(cx, cy), r, color.copy(alpha = alpha))
                }
            }
        }
        AmbientMotif.STARLIGHT -> {
            val count = 8
            for (i in 0 until count) {
                val seed = i * 2.13f
                val xFrac = ((i * 0.217f + 0.09f) % 0.86f) + 0.07f
                val yFrac = ((i * 0.163f + 0.06f) % 0.62f) + 0.05f
                val twinkle = 0.28f + 0.72f * (0.5f + 0.5f * sin(elapsedSeconds * (1.2f + (i % 3) * 0.45f) + seed))
                val cx = width * xFrac
                val cy = height * yFrac
                val r = (4.5f + (i % 3) * 2.2f) * density * (0.85f + 0.25f * twinkle)
                val color = if (i % 3 == 0) Color(0xFF7AF2CA) else Color(0xFFFFE7A0)
                drawSparkleStar(Offset(cx, cy), r, color.copy(alpha = (if (isDark) 0.42f else 0.28f) * twinkle))
            }
        }
        AmbientMotif.CINEMA_LIGHT -> {
            val count = 8
            for (i in 0 until count) {
                val seed = i * 1.73f
                val speedY = 0.018f + (i % 3) * 0.006f
                val yFrac = 1.06f - ((elapsedSeconds * speedY + seed * 0.27f) % 1.12f)
                val xFrac = ((i * 0.193f + 0.08f) % 0.84f) + 0.08f
                val drift = sin(elapsedSeconds * 0.65f + seed) * 18f * density
                val cx = width * xFrac + drift
                val cy = height * yFrac
                val pulse = 0.55f + 0.45f * sin(elapsedSeconds * 1.3f + seed)
                val r = (8f + (i % 4) * 5.5f) * density
                val tint = if (i % 2 == 0) accent else Color.White
                val alpha = (if (isDark) 0.18f else 0.22f) * pulse
                drawCircle(
                    Brush.radialGradient(listOf(tint.copy(alpha = alpha), Color.Transparent), Offset(cx, cy), r),
                    r,
                    Offset(cx, cy),
                )
            }
        }
        AmbientMotif.TIME_LIGHT -> {
            val count = 8
            for (i in 0 until count) {
                val seed = i * 1.91f
                val speedY = 0.022f + (i % 3) * 0.007f
                val yFrac = 1.05f - ((elapsedSeconds * speedY + seed * 0.31f) % 1.10f)
                val xFrac = ((i * 0.171f + 0.09f) % 0.82f) + 0.09f
                val sway = cos(elapsedSeconds * 0.72f + seed) * 15f * density
                val cx = width * xFrac + sway
                val cy = height * yFrac
                val twinkle = 0.40f + 0.60f * (0.5f + 0.5f * sin(elapsedSeconds * 1.6f + seed))
                val r = (4.2f + (i % 3) * 2.2f) * density
                val tint = if (i % 2 == 0) accent else Color.White
                drawSparkleStar(Offset(cx, cy), r, tint.copy(alpha = (if (isDark) 0.34f else 0.28f) * twinkle))
            }
        }
        AmbientMotif.AURORA_BUBBLES -> {
            val count = 6
            for (i in 0 until count) {
                val seed = i * 1.81f
                val speedY = 0.025f + (i % 3) * 0.008f
                val yFrac = 1.08f - ((elapsedSeconds * speedY + seed * 0.27f) % 1.16f)
                val xFrac = ((i * 0.19f + 0.10f) % 0.82f) + 0.09f
                val sway = sin(elapsedSeconds * 0.7f + seed) * 14f * density
                val cx = width * xFrac + sway
                val cy = height * yFrac
                val r = (6f + (i % 3) * 3.5f) * density
                val color = if (i % 2 == 0) Color(0xFF4BF5D3) else Color(0xFF66C8FF)
                val alpha = if (isDark) 0.20f else 0.24f
                drawCircle(color.copy(alpha = alpha * 0.45f), r, Offset(cx, cy))
                drawCircle(color.copy(alpha = alpha), r, Offset(cx, cy), style = Stroke(width = 1.1f * density))
            }
        }
        AmbientMotif.SUNSET_ORBS -> {
            val count = 6
            for (i in 0 until count) {
                val seed = i * 1.49f
                val speedY = 0.022f + (i % 3) * 0.007f
                val yFrac = 1.08f - ((elapsedSeconds * speedY + seed * 0.33f) % 1.16f)
                val xFrac = ((i * 0.21f + 0.08f) % 0.84f) + 0.08f
                val cx = width * xFrac
                val cy = height * yFrac
                val r = (10f + (i % 3) * 5f) * density
                val color = if (i % 2 == 0) Color(0xFFFF8A75) else Color(0xFFFFB2D0)
                val alpha = if (isDark) 0.16f else 0.20f
                drawCircle(
                    Brush.radialGradient(listOf(color.copy(alpha = alpha), Color.Transparent), Offset(cx, cy), r),
                    r,
                    Offset(cx, cy),
                )
            }
        }
        AmbientMotif.BAMBOO_LEAVES -> for (i in 0 until 6) {
            val fall = (i * 0.37f + elapsedSeconds * (0.023f + i * 0.001f)) % 1f
            val sway = sin(elapsedSeconds * 0.48f + i)
            val x = width * ((i * 0.173f + 0.18f * fall) % 1f) + sway * 7f * density
            val y = height * (1.12f * fall - 0.06f)
            val r = (7f + i % 3) * density
            withTransform({
                translate(x, y)
                rotate(32f + 21f * sway, Offset.Zero)
                scale(r, r, Offset.Zero)
            }) {
                drawPath(BambooLeaf, if (isDark) Mint else JadeTrack[0], alpha = 0.32f)
            }
        }
        AmbientMotif.DEEP_BUBBLES -> for (i in 0 until 7) {
            val rise = (i * 0.39f + elapsedSeconds * (0.022f + i * 0.0015f)) % 1f
            val x = width * (0.06f + i * 0.145f) + sin(elapsedSeconds * 0.45f + i) * 8f * density
            drawBubble(Offset(x, height * (1.06f - 1.12f * rise)), (3f + i % 4) * density,
                i, if (isDark) 0.48f else 0.37f)
        }
        AmbientMotif.FILM_GRAIN_LIGHT -> for (i in 0 until 6) {
            val phase = elapsedSeconds * 0.6f + i * 2.31f
            val x = width * (0.09f + i * 0.16f) + 8f * density * cos(phase)
            val rise = (elapsedSeconds * 0.019f + i * 0.37f) % 1f
            val pulse = 0.65f + 0.32f * sin(phase)
            drawFilmDust(Offset(x, height * (1.06f - 1.12f * rise)), (2.2f + i % 3) * density,
                pulse * (if (isDark) 0.6f else 0.42f))
        }
        AmbientMotif.AURORA_RIBBON -> for (i in 0 until 6) {
            val twinkle = 0.35f + 0.65f * (0.5f + 0.5f * sin(elapsedSeconds * (1.15f + (i % 3) * 0.35f) + i * 1.7f))
            val center = Offset(
                width * (0.08f + i * 0.165f) + sin(elapsedSeconds * 0.45f + i) * 6f * density,
                height * (0.08f + (i * 0.17f) % 0.44f),
            )
            val r = (3.8f + (i % 3) * 1.6f) * density * (0.82f + 0.26f * twinkle)
            val color = when (i % 3) {
                0 -> if (isDark) AuroraEmerald else Color(0xFF0F8278)
                1 -> if (isDark) AuroraCyan else Color(0xFF0A75AD)
                else -> if (isDark) Color(0xFFC8B2FF) else Color(0xFF6B4EC9)
            }
            val alpha = (if (isDark) 0.42f else 0.28f) * twinkle
            drawCircle(
                Brush.radialGradient(listOf(color.copy(alpha = alpha * 0.55f), Color.Transparent), center, r * 2.0f),
                r * 2.0f,
                center,
            )
            drawSparkleStar(center, r, color.copy(alpha = alpha))
        }
        AmbientMotif.NONE -> Unit
    }
}
