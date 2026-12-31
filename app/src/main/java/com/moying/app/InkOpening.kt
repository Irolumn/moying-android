package com.moying.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.core.graphics.PathParser
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Draw over the live app. Only the draw phase observes the clock. */
@Composable
internal fun InkOpening(reducedMotion: Boolean, finish: () -> Unit) {
    if (reducedMotion) {
        LaunchedEffect(Unit) { finish() }
        return
    }
    val mark = stringResource(R.string.brand_mark_path)
    val spark = stringResource(R.string.brand_sparkle_path)
    val renderer = remember(mark, spark) { InkRenderer(mark, spark) }
    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        while (clock.floatValue < 1f) {
            val now = withFrameNanos { it }
            // Bound cold-start stalls so a slow first layout cannot skip the whole formation.
            clock.floatValue = (clock.floatValue + (now - last).coerceIn(0L, 64_000_000L) / 2_260_000_000f).coerceAtMost(1f)
            last = now
        }
        finish()
    }
    BackHandler(onBack = finish)
    ComposeCanvas(Modifier.fillMaxSize().clickable(
        interactionSource = remember { MutableInteractionSource() }, indication = null,
        role = Role.Button, onClickLabel = "跳过开场动画", onClick = finish,
    )) {
        renderer.draw(drawContext.canvas.nativeCanvas, size.width, size.height, clock.floatValue)
    }
}

private fun ramp(t: Float, a: Float, b: Float) = ((t - a) / (b - a)).coerceIn(0f, 1f)
private fun smooth(t: Float, a: Float, b: Float): Float {
    val u = ramp(t, a, b)
    return u * u * (3f - 2f * u)
}

private class InkRenderer(mark: String, spark: String) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeJoin = Paint.Join.ROUND }
    private val face = requireNotNull(PathParser.createPathFromPathData(mark)).apply { fillType = Path.FillType.EVEN_ODD }
    private val aperture = requireNotNull(PathParser.createPathFromPathData(mark.substring(mark.lastIndexOf('M'))))
    private val star = requireNotNull(PathParser.createPathFromPathData(spark))
    private val hole = Path()
    private val matte = Path()
    private val matrix = Matrix()
    private val quad = floatArrayOf(20f,20f, 86f,20f, 86f,84f, 20f,84f)
    private val projected = FloatArray(8)
    private val ink = InkStreams()
    private val glow = RadialGradient(0f, 0f, 1f, intArrayOf(0xff483a90.toInt(), 0xff211b4e.toInt(), 0xff0c0a20.toInt()),
        floatArrayOf(0f, .56f, 1f), Shader.TileMode.CLAMP)
    private val bloom = RadialGradient(0f, 0f, 1f, intArrayOf(0xffecffff.toInt(), 0x8876dfff.toInt(), 0x0032adff),
        floatArrayOf(0f, .22f, 1f), Shader.TileMode.CLAMP)
    private val enamel = LinearGradient(32f, 36f, 76f, 75f,
        intArrayOf(0xfff1dcff.toInt(), 0xffc7acff.toInt(), 0xff9de0ff.toInt(), 0xff78f6cf.toInt(), 0xffc9fff2.toInt()),
        floatArrayOf(0f, .21f, .53f, .86f, 1f), Shader.TileMode.CLAMP)
    private val bevel = LinearGradient(50f, 37f, 55f, 75f,
        intArrayOf(0xffc6b7ff.toInt(), 0xff584bba.toInt(), 0xff3067ab.toInt(), 0xff2fb9b9.toInt()),
        null, Shader.TileMode.CLAMP)
    private val light = LinearGradient(-9f,0f,9f,0f, intArrayOf(0x00ffffff,0x9fffffff.toInt(),0x00ffffff),
        null, Shader.TileMode.CLAMP)

    private fun fill(color: Int, opacity: Float = 1f, shader: Shader? = null, stroke: Float = 0f): Paint {
        paint.shader = shader
        paint.color = color
        paint.alpha = (255 * opacity.coerceIn(0f, 1f)).toInt()
        paint.style = if (stroke > 0f) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = stroke
        return paint
    }

    private fun halo(c: Canvas, radius: Float, shader: Shader, alpha: Float) {
        if (alpha <= 0f || radius <= 0f) return
        c.save()
        c.scale(radius, radius)
        c.drawCircle(0f, 0f, 1f, fill(Color.WHITE, alpha, shader))
        c.restore()
    }

    // Project a plane of the extruded launcher mark. The optical axis travels from the
    // centre of the silhouette to the in-centre of its playback cutout before the dolly.
    private fun project(z: Float, yaw: Float, pitch: Float, roll: Float, unit: Float, approach: Float) {
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cx = cos(pitch)
        val sx = sin(pitch)
        val cr = cos(roll)
        val sr = sin(roll)
        val pivotX = 53.5f - 2.1f * approach
        val pivotY = 51.8f + 7.6f * approach
        var i = 0
        while (i < 8) {
            val x = quad[i] - pivotX
            val y = quad[i + 1] - pivotY
            val rx = cy * x - sy * z
            val rz = sy * x + cy * z
            val ry = cx * y + sx * rz
            val scale = unit * 115f / (115f + cx * rz - sx * y)
            projected[i] = (rx * cr - ry * sr) * scale
            projected[i + 1] = (rx * sr + ry * cr) * scale
            i += 2
        }
        matrix.setPolyToPoly(quad, 0, projected, 0, 4)
    }

    fun draw(c: Canvas, width: Float, height: Float, t: Float) {
        if (width <= 0f || height <= 0f || t >= 1f) return
        val span = min(width, height)
        val radius = hypot(width, height) * .5f
        val formation = smooth(t, .314f, .55f)
        val turn = 1f - smooth(t, .34f, .727f)
        val approach = smooth(t, .65f, .846f)
        val dive = ramp(t, .681f, 1f)
        val yaw = .73f * turn - .085f * sin(approach * PI.toFloat())
        val pitch = .33f * turn + .084f * (1f - approach)
        val roll = -.24f * turn
        val density = span / 160f
        val base = min(span * .00625f, 9.5f) * (.52f + .48f * formation + .045f * sin(PI.toFloat() * smooth(t,.38f,.66f)))
        val end = radius / 4.1f
        // Smoothly accelerate in camera space instead of linearly interpolating screen scale.
        val travel = dive * dive * (2.3f - 1.3f * dive)
        val unit = base * (end / base).pow(travel)
        val depth = 5.3f + 22f * dive * dive
        val reveal = smooth(t, .699f, .945f)
        c.save()
        c.translate(width * .5f, height * .5f)
        if (reveal > 0f) {
            project(depth, yaw, pitch, roll, unit, approach)
            aperture.transform(matrix, hole)
            c.drawPath(hole, fill(0xff0c0a20.toInt(), 1f - reveal))
            c.clipOutPath(hole)
        }
        c.drawColor(0xff0c0a20.toInt())
        halo(c, span * (.84f + .24f * formation), glow, smooth(t, 0f, .28f))
        if (t < .59f) ink.draw(c, span, radius, t)
        val pulse = smooth(t, .24f, .39f) * (1f - smooth(t, .39f, .59f))
        halo(c, span * (.10f + pulse * .33f), bloom, pulse * .76f)
        if (t < .39f) {
            c.drawCircle(0f, 0f, density * (1.8f + 4f * pulse), fill(0xffd4e6ff.toInt(), 1f - smooth(t, .27f, .39f)))
        }
        if (formation > 0f) {
            c.save()
            if (formation < 1f) {
                matte.rewind()
                matte.addCircle(0f, 0f, unit * 40f * sqrt(formation), Path.Direction.CW)
                c.clipPath(matte)
            }
            // Draw back to front: the slanted edges and the inside of the triangle use
            // the same perspective as the front face, including during camera motion.
            for (i in 12 downTo 0) {
                project(depth * (i / 12f), yaw, pitch, roll, unit, approach)
                c.save()
                c.concat(matrix)
                if (i > 0) {
                    c.drawPath(face, fill(Color.WHITE, shader = bevel))
                    c.drawPath(face, fill(0xff140e4b.toInt(), .55f * (i / 12f)))
                    if (i == 12 || i == 5) c.drawPath(aperture, fill(0xffb6ffff.toInt(), .72f, stroke = .19f))
                } else {
                    c.drawPath(face, fill(Color.WHITE, shader = enamel))
                    c.drawPath(face, fill(Color.WHITE, .71f, stroke = .46f))
                    if (t >= .476f && t <= .744f) {
                        c.save()
                        c.clipPath(face)
                        c.translate(13f + 98f * ramp(t,.476f,.744f), 56f)
                        c.rotate(23f)
                        c.drawRect(-10f, -50f, 10f, 50f, fill(Color.WHITE, .86f, light))
                        c.restore()
                    }
                }
                c.restore()
            }
            val twinkle = smooth(t, .429f, .588f)
            if (twinkle > 0f && dive < .92f) {
                c.concat(matrix)
                val size = twinkle + .22f * sin(PI.toFloat() * smooth(t,.51f,.687f))
                c.scale(size, size, 71f, 30f)
                c.drawPath(star, fill(0xffe9ffa6.toInt()))
                c.drawPath(star, fill(Color.WHITE, .8f, stroke = .32f))
            }
            c.restore()
        }
        c.restore()
    }
}

/** Four travelling ink fronts. Project each centre line and draw nested pigment bands
 * along its local normal; fine filaments and detached drops follow the same flow. */
private class InkStreams {
    private val path = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val count = 72
    private val x = FloatArray(count + 1)
    private val y = FloatArray(count + 1)
    private val nx = FloatArray(count + 1)
    private val ny = FloatArray(count + 1)
    private val ink = intArrayOf(0xff8351d9.toInt(),0xff217cab.toInt(),0xff4452db.toInt(),0xff188c92.toInt())
    private val pearl = intArrayOf(0xffe6c0ff.toInt(),0xff8deaff.toInt(),0xffacaeff.toInt(),0xff80ffdc.toInt())

    private fun band(c: Canvas, a: Float, b: Float, color: Int, alpha: Float) {
        path.rewind()
        path.moveTo(x[0] + a * nx[0], y[0] + a * ny[0])
        for (i in 1..count) path.lineTo(x[i] + a * nx[i], y[i] + a * ny[i])
        for (i in count downTo 0) path.lineTo(x[i] + b * nx[i], y[i] + b * ny[i])
        path.close()
        paint.color = color
        paint.alpha = (255f * alpha.coerceIn(0f, 1f)).toInt()
        c.drawPath(path, paint)
    }

    fun draw(c: Canvas, span: Float, radius: Float, t: Float) {
        for (k in 0..3) {
            val p = (t - k * .019f) / .51f
            if (p <= 0f || p >= 1f) continue
            val fade = smooth(p,0f,.125f) * (1f - smooth(p,.70f,1f))
            val start = ramp(p,.215f,.99f)
            val end = ramp(p,0f,.636f)
            for (i in 0..count) {
                val along = i.toFloat() / count
                val u = start + (end - start) * along
                val theta = k * 1.571f - 1.25f + 3.04f * u + .48f * p +
                    .24f * sin(6.5f * u + k * 2.1f - 4f * p)
                val remaining = 1f - u
                val r = radius * 1.13f * remaining * (.89f + .11f * cos(11f*u + k))
                val z = span * .26f * sin(5f * u + k * 1.7f) * remaining
                val perspective = span / (span + z)
                x[i] = r * cos(theta) * perspective
                y[i] = r * sin(theta) * perspective
            }
            for (i in 0..count) {
                val along = i.toFloat() / count
                val tail = (i-1).coerceAtLeast(0)
                val head = (i+1).coerceAtMost(count)
                val dx = x[head] - x[tail]
                val dy = y[head] - y[tail]
                val width = span * (.022f + .005f * k) * sqrt(sin(PI.toFloat() * along).coerceAtLeast(0f)) *
                    (.92f + .18f * sin(11f*along - 7f*p + k) + .09f * sin(21f*along + 3f*p)) *
                    (.78f + .3f * along)
                val w = width / hypot(dx,dy).coerceAtLeast(.1f)
                nx[i] = -dy * w
                ny[i] = dx * w
            }
            band(c,-1.5f,1.5f,ink[k],fade * .12f)
            band(c,-1f,1f,ink[k],fade)
            band(c,-.78f,.47f,0xff100c39.toInt(),fade * .73f)
            band(c,-.9f,-.79f,pearl[k],fade * .7f)
            band(c,.36f,.92f,pearl[k],fade * .66f)
            band(c,.52f,.68f,Color.WHITE,fade * .78f)
            band(c,1.27f,1.32f,pearl[k],fade * .72f)
            band(c,-1.8f,-1.77f,pearl[k],fade * .65f)
            // Small droplets lag the leading edge, but accelerate as the jet converges.
            for (j in 1..13) {
                val i = count - j * 4
                val separation = (1.35f + .6f * sin(p * 7f + j) + .09f * j) * (if (j % 2 == 0) 1f else -1f)
                paint.color = pearl[k]
                paint.alpha = (fade * (215f - 9f * j)).toInt()
                val size = span * (.0012f + .00065f * (j % 5))
                c.drawCircle(x[i]+separation*nx[i],y[i]+separation*ny[i],size,paint)
            }
        }
    }
}
