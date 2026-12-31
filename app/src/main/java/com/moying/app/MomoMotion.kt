package com.moying.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** The glass shell and the light inside share the same pointer and cancellation rules. */
@Composable
internal fun Modifier.momoOrbClickable(
    touch: GlassTouchInteraction,
    shape: Shape,
    onClick: () -> Unit,
): Modifier = observeGlassTouch(touch, cancelOnDrag = true)
    .liquidGlassJelly(touch, reducedMotion = LocalReducedMotion.current)
    .clip(shape)
    .hapticClickableWithTouch(touchOwner = touch, onClick = onClick)

@Composable
internal fun MomoOrb(
    modifier: Modifier,
    thinking: Boolean = false,
    animate: Boolean = true,
    searching: Boolean = false,
    reply: Long = 0L,
    companion: Boolean = false,
    touch: GlassTouchInteraction? = null,
) {
    val accent = Theme.Colors.Accent.toArgb()
    val dark = Theme.isDark
    val glass = remember(accent, dark) { OrbGlass(accent, dark) }
    val quiet = !animate || LocalReducedMotion.current || LocalGlassPerformanceMode.current ||
        !LocalWindowInfo.current.isWindowFocused
    val context = LocalContext.current.applicationContext
    val power = remember(context) { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    val bloom = remember { Animatable(0f) }
    var previous by remember { mutableLongStateOf(reply) }
    LaunchedEffect(reply, quiet) {
        val changed = reply > previous
        previous = reply
        bloom.snapTo(0f)
        if (!quiet && changed && power?.isPowerSaveMode != true) {
            bloom.animateTo(1f, tween(140))
            bloom.animateTo(0f, tween(320))
        }
    }
    val period = when {
        searching -> 1_600L
        thinking -> 2_100L
        companion -> 10_400L
        else -> 7_800L
    }
    // No animation in the static header, background windows or power-saving mode.
    // Pace idle movement independently of 90/120 Hz panels; only the tiny layer invalidates.
    var phase by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(quiet, period) {
        if (quiet) return@LaunchedEffect
        var last = SystemClock.uptimeMillis()
        var checkPowerAt = 0L
        while (true) {
            val now = SystemClock.uptimeMillis()
            if (now >= checkPowerAt) {
                if (power?.isPowerSaveMode == true) {
                    delay(3_000L)
                    last = SystemClock.uptimeMillis()
                    continue
                }
                checkPowerAt = now + 3_000L
            }
            phase = (phase + (now - last).coerceIn(0L, 100L) / period.toFloat()) % 1f
            last = now
            delay(if (thinking || searching) 24L else 48L)
        }
    }
    Box(modifier.graphicsLayer {}.drawBehind {
        val press = if (quiet || touch == null) 0f else touch.pressProgress.coerceIn(0f, 1f)
        val release = if (quiet || touch == null) 0f else sin(PI.toFloat() * touch.releaseProgress)
        val pulse = if (quiet) 0f else maxOf(release, bloom.value)
        glass.paint(drawContext.canvas.nativeCanvas, size.width, size.height,
            phase, press, pulse, searching, thinking)
    })
}

/** Coordinates measure one glass radius. The reflected light stays still while three
 * independent aurora folds move through the tinted glass. Paths and shaders are reused. */
private class OrbGlass(accent: Int, dark: Boolean) {
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val silhouette = Path().apply { addCircle(0f, 0f, 1f, Path.Direction.CW) }
    private val veil = Path()
    private val glint = Path().apply {
        moveTo(-.79f, -.31f)
        cubicTo(-.70f, -.84f, -.08f, -1.02f, .30f, -.76f)
        cubicTo(-.15f, -.88f, -.57f, -.68f, -.79f, -.31f)
        close()
    }
    private val tile = Shader.TileMode.CLAMP
    private val rim = if (dark) 0xffa4eaff.toInt() else 0xff372377.toInt()
    private val halo = RadialGradient(0f, 0f, 1.15f, 0xff8661ff.toInt(), 0x009665ff, tile)
    private val ink = RadialGradient(-.18f, -.24f, 1.35f,
        intArrayOf(0xff5539cb.toInt(), 0xff161748.toInt(), 0xff160d44.toInt(), 0xff7a91ee.toInt()),
        floatArrayOf(0f, .47f, .83f, 1f), tile)
    private val cyan = LinearGradient(-.95f, -.23f, .68f, .36f,
        intArrayOf(0xff1481ed.toInt(), 0xff39ffea.toInt(), 0xff9efeff.toInt(), 0xff5363fa.toInt()),
        floatArrayOf(0f, .32f, .6f, 1f), tile)
    private val orchid = LinearGradient(-.66f, -.5f, .94f, .25f,
        intArrayOf(0xff5138f8.toInt(), 0xffc879ff.toInt(), 0xfffe8fcb.toInt(),
            ColorUtils.blendARGB(0xffff6b81.toInt(), accent, .28f)), null, tile)
    private val indigo = LinearGradient(-.58f, -.36f, .82f, .40f,
        intArrayOf(0xff3e33d7.toInt(), 0xff8a61ff.toInt(), 0xffe2cbff.toInt(), 0xff489dfc.toInt()), null, tile)
    private val caustic = RadialGradient(0f, 0f, 1f,
        intArrayOf(0x00a081ff,0x002968cc,0x99101653.toInt(),0x77b7edff,0xddccf6ff.toInt()),
        floatArrayOf(0f, .62f, .86f, .968f, 1f), tile)
    private val core = RadialGradient(0f, 0f, 1f,
        intArrayOf(Color.WHITE, 0xeebdffff.toInt(), 0x889dbdff.toInt(), 0x00716af9),
        floatArrayOf(0f, .17f, .49f, 1f), tile)

    private fun fill(shader: Shader?, alpha: Int = 255, color: Int = Color.WHITE): Paint {
        pen.shader = shader
        pen.color = color
        pen.alpha = alpha
        return pen
    }

    private fun fold(c: Canvas, color: Shader, angle: Float, swell: Float, bend: Float) {
        c.save()
        c.rotate(angle)
        veil.rewind()
        veil.moveTo(-1.1f, -.22f)
        veil.cubicTo(-.48f, -.98f + bend, .24f, .58f * swell, 1.1f, -.28f)
        veil.cubicTo(.53f, .86f + bend, -.32f, -.46f * swell, -1.1f, .40f)
        veil.close()
        c.drawPath(veil, fill(color, 222))
        c.restore()
    }

    fun paint(c: Canvas, w: Float, h: Float, phase: Float, press: Float, pulse: Float, searching: Boolean, thinking: Boolean) {
        val t = phase * (2f * PI.toFloat())
        val a = sin(t)
        val b = cos(t)
        val radius = minOf(w, h) * (.451f + .007f * b + .022f * pulse)
        if (radius <= 0f) return
        c.save()
        c.translate(w * .5f, h * .5f)
        c.scale(radius, radius)
        c.drawCircle(0f, 0f, 1.15f, fill(halo, 145))
        c.drawCircle(0f, 0f, 1.033f, fill(null, 210, rim))
        c.drawCircle(0f, 0f, 1f, fill(ink))
        c.save()
        c.clipPath(silhouette)
        val twist = 42f * press + 24f * pulse + if (searching) 360f * phase else 0f
        val lift = 1f + .34f * a + .46f * press
        fold(c, indigo, 55f + 28f * b + twist, lift, .25f * a)
        fold(c, orchid, 157f + 36f * a + twist, 1.16f - .49f * b, .32f * sin(t * 2))
        fold(c, cyan, -20f - 25f * b + twist, 1.12f + .43f * sin(2f * t), -.21f * a)
        c.restore()
        c.drawCircle(0f, 0f, 1f, fill(caustic))
        c.save()
        c.translate(.08f * a, .09f * b)
        val shine = .49f + .31f * press + .39f * pulse + if (thinking) .15f * sin(t * 3f) else .08f * a
        c.scale(shine, shine)
        c.drawCircle(0f, 0f, 1f, fill(core))
        c.restore()
        c.drawPath(glint, fill(null, 188))
        c.drawCircle(-.54f, -.55f, .088f, fill(null, 222))
        c.drawCircle(.63f, .49f, .055f, fill(null, 195))
        c.restore()
    }
}
