package com.moying.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.Build
import android.os.Process
import android.view.Choreographer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.PathParser
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** The app may be doing IO, layout or image uploads when the first ink enters the frame.
 * A translucent surface lets the compositor advance the artwork independently of Compose. */
@Composable
internal fun InkOpening(reducedMotion: Boolean, finish: () -> Unit) {
    val done = rememberUpdatedState(finish)
    LaunchedEffect(reducedMotion) {
        // A lost surface must never leave the viewer stuck behind an invisible click target.
        if (!reducedMotion) delay(4_500L)
        done.value()
    }
    if (reducedMotion) return
    BackHandler(onBack = finish)
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context -> InkSurface(context) { done.value() } },
    )
}

internal const val INK_DURATION_NS = 2_470_000_000L

// Protect the forming logo from cold-start jumps. Once the camera moves, follow the
// display clock so a slow buffer swap doesn't stretch all remaining frames.
internal fun advanceInkClock(elapsed: Long, delta: Long): Long {
    val remaining = INK_DURATION_NS - elapsed
    val cap = if (elapsed < 1_560_000_000L) 40_000_000L else remaining
    return elapsed + delta.coerceIn(0L, cap)
}

// The rounded opening around (51.4, 59.4) contains a circle of radius 5.4 logo units.
// Keep a margin for the luminous stroke. Valid only when the camera is face-on.
internal fun inkPastViewport(unit: Float, z: Float, radius: Float): Boolean =
    unit * 115f * 5.2f >= radius * (115f + z)

// Exact 6-plane conservative inner chord hexagon of the rounded aperture
// (46,51)-(48,50)-(64,58)-(64,61)-(47,69)-(44,68) relative to optical centre (51.4, 59.4).
// Returns true iff every viewport corner (plus strokePadPx) is strictly inside the aperture.
internal fun inkAperturePastViewport(
    unit: Float,
    z: Float,
    halfWidth: Float,
    halfHeight: Float,
    strokePadPx: Float = 0f,
    logoInset: Float = 0f,
): Boolean {
    if (halfWidth <= 0f || halfHeight <= 0f) return true
    val scale = unit * 115f / (115f + z)
    if (scale <= 0f) return false
    return (9.9281f - logoInset) * scale >= halfWidth * 0.44721f + halfHeight * 0.89443f + strokePadPx &&
        (6.8871f - logoInset) * scale >= halfWidth * 0.44721f + halfHeight * 0.89443f + strokePadPx &&
        (12.6000f - logoInset) * scale >= halfWidth + strokePadPx &&
        (6.8128f - logoInset) * scale >= halfWidth * 0.42580f + halfHeight * 0.90482f + strokePadPx &&
        (10.4988f - logoInset) * scale >= halfWidth * 0.31623f + halfHeight * 0.94868f + strokePadPx &&
        (6.3445f - logoInset) * scale >= halfWidth * 0.99315f + halfHeight * 0.11684f + strokePadPx
}

// Conservative box strictly inside the outer M-silhouette (with 1.2 logo-unit stroke margin).
// Once exceeded at face-on camera, zero pixels of the outer M-contour remain in the viewport.
internal fun inkOuterFacePastViewport(scale: Float, halfWidth: Float, halfHeight: Float): Boolean =
    scale > 0f && scale * 16.5f >= halfWidth && scale * 10.8f >= halfHeight

internal fun inkStarPastViewport(scale: Float, halfWidth: Float, halfHeight: Float): Boolean =
    scale > 0f && (scale * 9.2f >= halfWidth || scale * 21.0f >= halfHeight)

// Keep the original front and back planes at every angle. Only the near-coincident
// intermediate sidewall slices go away as the camera turns towards the aperture.
internal fun inkBevelSlices(approach: Float): Int = when {
    approach >= .9f -> 1
    approach >= .66f -> 2
    approach >= .4f -> 3
    approach >= .2f -> 5
    else -> 7
}

private class InkSurface(context: Context, val finish: () -> Unit) : SurfaceView(context), SurfaceHolder.Callback {
    private val surfaceLock = Any()
    @Volatile private var worker: HandlerThread? = null
    @Volatile private var surfaceActive = false

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
        setBackgroundColor(0xff0c0a20.toInt())
        contentDescription = "跳过开场动画"
        setOnClickListener { finish() }
    }

    private fun requestSeamlessHighFrameRate(holder: SurfaceHolder) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val targetHz = display?.refreshRate?.takeIf { it.isFinite() && it >= 60f } ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                holder.surface.setFrameRate(
                    targetHz,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                )
            } else {
                holder.surface.setFrameRate(targetHz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        requestSeamlessHighFrameRate(holder)
        val thread = HandlerThread("MoyingInk", Process.THREAD_PRIORITY_DISPLAY)
        synchronized(surfaceLock) {
            surfaceActive = true
            worker = thread
        }
        thread.start()
        Handler(thread.looper).post {
            if (worker !== thread || !surfaceActive) return@post
            val frames = Choreographer.getInstance()
            val renderer = InkRenderer(context.getString(R.string.brand_mark_path), context.getString(R.string.brand_sparkle_path))
            val tick = object : Choreographer.FrameCallback {
                var previous = 0L
                var elapsed = 0L

                override fun doFrame(frameTimeNanos: Long) {
                    if (worker !== thread || !surfaceActive) return
                    val first = previous == 0L
                    if (!first) elapsed = advanceInkClock(elapsed, frameTimeNanos - previous)
                    previous = frameTimeNanos
                    val progress = elapsed / INK_DURATION_NS.toFloat()
                    // Register for the next VSync before posting so near-boundary buffer swaps
                    // on 120 Hz LTPO displays never slip an extra VSync interval.
                    frames.postFrameCallback(this)
                    var visible = false
                    var failed = false
                    synchronized(surfaceLock) {
                        if (!surfaceActive || worker !== thread || !holder.surface.isValid) {
                            frames.removeFrameCallback(this)
                            return
                        }
                        try {
                            val c = holder.lockHardwareCanvas()
                            try {
                                visible = renderer.draw(c, c.width.toFloat(), c.height.toFloat(), progress)
                            } finally {
                                holder.unlockCanvasAndPost(c)
                            }
                        } catch (_: RuntimeException) {
                            failed = true
                        }
                    }
                    if (failed) {
                        frames.removeFrameCallback(this)
                        post { if (worker === thread) finish() }
                        return
                    }
                    if (first) post { if (worker === thread) background = null }
                    if (!visible || worker !== thread || !surfaceActive) {
                        frames.removeFrameCallback(this)
                        if (!visible) post { if (worker === thread) finish() }
                    }
                }
            }
            frames.postFrameCallback(tick)
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val thread = synchronized(surfaceLock) {
            surfaceActive = false
            val current = worker
            worker = null
            current
        }
        thread?.quitSafely()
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
    private val revealPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff0c0a20.toInt()
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }
    private val frontCutout = Path()
    private val shade = Matrix()
    private val matrix = Matrix()
    private val quad = floatArrayOf(20f,20f, 86f,20f, 86f,84f, 20f,84f)
    private val projected = FloatArray(8)
    private val ink by lazy(LazyThreadSafetyMode.NONE) { InkStreams() }
    private val pigment = if (Build.VERSION.SDK_INT >= 33) runCatching { InkPigment() }.getOrNull() else null
    private val tunnel = if (Build.VERSION.SDK_INT >= 33) runCatching { InkTunnel() }.getOrNull() else null
    private var tunnelWarmedUp = false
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

    private fun drawSky(c: Canvas, halfW: Float, halfH: Float, span: Float) {
        shade.setScale(span * 1.08f, span * 1.08f)
        glow.setLocalMatrix(shade)
        c.drawRect(-halfW, -halfH, halfW, halfH, fill(Color.WHITE, shader = glow))
    }

    // Project a plane of the extruded launcher mark. The optical axis travels from the
    // centre of the silhouette to the in-centre of its playback cutout before the dolly.
    private fun project(z: Float, yaw: Float, pitch: Float, roll: Float, unit: Float, approach: Float) {
        if (approach == 1f && yaw == 0f && pitch == 0f && roll == 0f) {
            val scale = unit * 115f / (115f + z)
            matrix.setScale(scale, scale)
            matrix.postTranslate(-51.4f * scale, -59.4f * scale)
            return
        }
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

    // Behind the short solid bevel the camera enters a triangular tunnel. Its circular
    // cross-section in camera space is replaced by the actual rounded cutout. Layers
    // are spaced in depth, not in screen pixels. Only thin lines are redrawn over the wall.
    private val wall = Path()
    private val wallShader = LinearGradient(0f, -.42f, .15f, .45f, intArrayOf(
        0xff57349c.toInt(), 0xff252052.toInt(), 0xff0a1231.toInt(), 0xff1b5383.toInt(), 0xff60d5d8.toInt(),
    ), null, Shader.TileMode.CLAMP)
    private val strands = FloatArray(18 * 4)
    private val innerLip = LinearGradient(44f, 50f, 57f, 68f, intArrayOf(
        0xff533886.toInt(), 0xff3d7cca.toInt(), 0xffccffff.toInt(),
    ), null, Shader.TileMode.CLAMP)
    private val edgeLight = LinearGradient(41f, 37f, 64f, 75f, intArrayOf(
        0xfff8f5ff.toInt(), 0xffbea8fa.toInt(), 0xffe4ffff.toInt(), 0xff4cabbd.toInt(),
    ), null, Shader.TileMode.CLAMP)

    private fun drawStrands(
        c: Canvas,
        halfW: Float,
        halfH: Float,
        span: Float,
        unit: Float,
        rim: Float,
        far: Float,
        dive: Float,
        nearTrim: Float = 0f,
    ) {
        if (far - rim < .01f) return
        val strength = smooth(dive, .34f, .65f)
        if (strength <= .005f) return
        val phase = dive * dive * 3.7f
        val maxW = halfW + span * .02f
        val maxH = halfH + span * .02f
        var count = 0
        for (i in 0 until 18) {
            val q = (i % 6 + .48f) / 6f
            val dx = when (i / 6) {
                0 -> 48f + 16f * q
                1 -> 64f - 17f * q
                else -> 44f + 2f * q
            } - 51.4f
            val dy = when (i / 6) {
                0 -> 50f + 8f * q
                1 -> 61f + 8f * q
                else -> 68f - 17f * q
            } - 59.4f
            val z = (i * .618f + 5f - phase) % 1f
            val z0 = (z - .15f).coerceAtLeast(nearTrim)
            if (z <= z0 + .002f) continue
            val scale0 = unit * 115f / (115f + rim + (far - rim) * z0)
            val scale1 = unit * 115f / (115f + rim + (far - rim) * z)
            val x0 = dx * scale0
            val y0 = dy * scale0
            val x1 = dx * scale1
            val y1 = dy * scale1
            // Skip segments whose bounding box lies completely outside the viewport.
            if ((x0 < -maxW && x1 < -maxW) || (x0 > maxW && x1 > maxW) ||
                (y0 < -maxH && y1 < -maxH) || (y0 > maxH && y1 > maxH)
            ) continue
            strands[count++] = x0
            strands[count++] = y0
            strands[count++] = x1
            strands[count++] = y1
        }
        if (count > 0) {
            c.drawLines(strands, 0, count, fill(0xffdbfcff.toInt(), .47f * strength, stroke = span * .0017f))
        }
    }

    private fun passageFallback(
        c: Canvas,
        halfW: Float,
        halfH: Float,
        span: Float,
        unit: Float,
        rim: Float,
        far: Float,
        dive: Float,
        inside: Boolean,
    ) {
        if (far - rim < .01f) return
        // Camera is square to the face at this point. Draw a hollow ring, keeping the
        // far aperture perfectly transparent, even when the near walls leave the viewport.
        if (inside) {
            wall.rewind()
            wall.addRect(-halfW, -halfH, halfW, halfH, Path.Direction.CW)
        } else {
            project(rim, 0f, 0f, 0f, unit, 1f)
            aperture.transform(matrix, wall)
        }
        wall.fillType = Path.FillType.EVEN_ODD
        wall.addPath(hole)
        shade.setScale(span, span)
        wallShader.setLocalMatrix(shade)
        c.drawPath(wall, fill(Color.WHITE, shader = wallShader))

        val strength = smooth(dive, .34f, .65f)
        val phase = dive * dive * 3.7f
        for (i in 0..5) {
            val f = (i + 1f - phase % 1f) / 6f
            val z = rim + (far - rim) * f
            val intensity = strength * sin(PI.toFloat() * f)
            val scale = unit * 115f / (115f + z)
            val thickness = (scale * .043f).coerceIn(.75f, span * .006f)
            if (intensity < .005f || inkAperturePastViewport(unit, z, halfW, halfH, strokePadPx = thickness * 3f)) continue
            project(z, 0f, 0f, 0f, unit, 1f)
            val tint = if (f < .53f) 0xff9beaff.toInt() else 0xffaf9eff.toInt()
            c.save()
            c.concat(matrix)
            c.drawPath(aperture, fill(tint, .12f * intensity, stroke = thickness * 5f / scale))
            c.drawPath(aperture, fill(tint, .85f * intensity, stroke = thickness / scale))
            c.restore()
        }
        drawStrands(c, halfW, halfH, span, unit, rim, far, dive)
        c.drawPath(hole, fill(0xffb0ffff.toInt(), .78f * strength, stroke = span * .0028f))
    }

    fun draw(c: Canvas, width: Float, height: Float, t: Float): Boolean {
        if (t >= 1f) {
            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            return false
        }
        if (width <= 0f || height <= 0f) return true
        val halfW = width * .5f
        val halfH = height * .5f
        val span = min(width, height)
        val radius = hypot(width, height) * .5f
        val formation = smooth(t, .29f, .535f)
        val turn = 1f - smooth(t, .32f, .642f)
        val approach = smooth(t, .603f, .749f)
        val dive = ramp(t, .636f, 1f)
        val yaw = .65f * turn + .39f * (1f - approach)
        val pitch = .17f * turn + .244f * (1f - approach)
        val roll = -.32f * turn + .055f * (1f - approach)
        val density = span / 160f
        val base = min(span * .00725f, 11f) * (.52f + .48f * formation + .05f * sin(PI.toFloat() * smooth(t,.38f,.63f)))
        val end = radius / 1.54f
        // Smoothly accelerate in camera space instead of linearly interpolating screen scale.
        val travel = dive * dive * (2.32f - 1.32f * dive)
        val unit = base * (end / base).pow(travel)
        val depth = 11.8f
        val far = depth + 208f * smooth(t, .75f, .98f)
        val reveal = smooth(t, .645f, .936f)
        // Release the overlay as soon as the far aperture + luminous rim clears all four corners
        // of the viewport instead of drawing giant invisible off-screen frames.
        val holePad = span * .003f + 2f
        if (reveal == 1f && approach == 1f && inkAperturePastViewport(unit, far, halfW, halfH, strokePadPx = holePad)) {
            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            return false
        }
        val inside = approach == 1f &&
            inkAperturePastViewport(unit, 0f, halfW, halfH, logoInset = .55f) &&
            inkAperturePastViewport(unit, depth, halfW, halfH, logoInset = .15f)
        val scaleDepth = unit * 115f / (115f + depth)
        val outerPast = approach == 1f && inkOuterFacePastViewport(scaleDepth, halfW, halfH)
        val useTunnelShader = Build.VERSION.SDK_INT >= 33 && tunnel != null && dive > 0f && approach == 1f
        val frontInShader = useTunnelShader && !inside && outerPast

        if (dive == 0f && !tunnelWarmedUp && Build.VERSION.SDK_INT >= 33 && tunnel != null) {
            tunnelWarmedUp = true
            tunnel.warmUp(c)
        }
        c.save()
        c.translate(halfW, halfH)
        if (dive > 0f) {
            if (useTunnelShader) {
                // The rim is the largest of all six projected rings. Bound the expensive
                // ray tests by the control hull of its three quadratic corners, plus AA.
                // Once the shader owns the enamel as well, it needs the full viewport.
                val bounded = !inside && !frontInShader &&
                    (scaleDepth * 22f < halfH * 1.7f || scaleDepth * 22f < halfW * 1.7f)
                if (bounded) {
                    drawSky(c, halfW, halfH, span)
                    val pad = span * .004f + 3f
                    c.save()
                    c.clipRect(-7.4f * scaleDepth - pad, -10.4f * scaleDepth - pad,
                        14.6f * scaleDepth + pad, 11.6f * scaleDepth + pad)
                }
                tunnel!!.draw(
                    canvas = c,
                    w = width,
                    h = height,
                    span = span,
                    unit = unit,
                    rim = depth,
                    far = far,
                    dive = dive,
                    reveal = reveal,
                    drawSky = !inside,
                    drawFront = frontInShader,
                )
                if (bounded) c.restore()
                drawStrands(c, halfW, halfH, span, unit, depth, far, dive, nearTrim = if (frontInShader) .015f else 0f)
            } else {
                // Fallback for pre-Android 13 or the brief tilted transition before approach == 1.
                project(far, yaw, pitch, roll, unit, approach)
                aperture.transform(matrix, hole)
                // One opaque fill + a small SRC cutout instead of clearing and then
                // rasterizing an inverse path the size of the display every frame.
                if (!inside) drawSky(c, halfW, halfH, span)
                else c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                revealPaint.alpha = (255f * (1f - reveal)).roundToInt()
                c.drawPath(hole, revealPaint)
                passageFallback(c, halfW, halfH, span, unit, depth, far, dive, inside)
            }
        } else {
            c.drawColor(0xff0c0a20.toInt())
            halo(c, span * (.84f + .24f * formation), glow, smooth(t, 0f, .28f))
        }
        if (t < .59f) {
            if (Build.VERSION.SDK_INT >= 33 && pigment != null) pigment.draw(c, width, height, t / .51f)
            else ink.draw(c, span, radius, t)
        }
        val pulse = smooth(t, .20f, .37f) * (1f - smooth(t, .37f, .585f))
        halo(c, span * (.10f + pulse * .33f), bloom, pulse * .76f)
        if (t < .39f) {
            c.drawCircle(0f, 0f, density * (1.8f + 4f * pulse), fill(0xffd4e6ff.toInt(), 1f - smooth(t, .27f, .39f)))
        }
        if (formation > 0f && !inside && !frontInShader) {
            c.save()
            if (formation < 1f) {
                matte.rewind()
                matte.addCircle(0f, 0f, unit * 40f * sqrt(formation), Path.Direction.CW)
                c.clipPath(matte)
            }
            // Draw back to front: the slanted edges and the inside of the triangle use
            // the same perspective as the front face, including during camera motion.
            // Once the camera is almost perpendicular the back face alone spans the sidewall.
            // Keep the narrow rim as an outline, without redrawing a stack of opaque full screens.
            val slices = inkBevelSlices(approach)
            for (i in slices downTo 0) {
                val zSlice = depth * i / slices
                project(zSlice, yaw, pitch, roll, unit, approach)
                c.save()
                if (outerPast && slices == 1) {
                    // API < 33 fallback once outer M-silhouette leaves viewport: avoid stroking
                    // the massive off-screen outer contour by using a screen-sized cutout path.
                    frontCutout.rewind()
                    frontCutout.fillType = Path.FillType.EVEN_ODD
                    val invScale = (115f + zSlice) / (unit * 115f)
                    val lLeft = 51.4f - halfW * invScale
                    val lTop = 59.4f - halfH * invScale
                    val lRight = 51.4f + halfW * invScale
                    val lBottom = 59.4f + halfH * invScale
                    frontCutout.addRect(lLeft, lTop, lRight, lBottom, Path.Direction.CW)
                    frontCutout.addPath(aperture)
                    c.concat(matrix)
                    if (i > 0) {
                        c.drawPath(frontCutout, fill(Color.WHITE, shader = bevel))
                        c.drawPath(aperture, fill(0xffb6ffff.toInt(), .85f, stroke = .24f))
                    } else {
                        c.drawPath(frontCutout, fill(Color.WHITE, shader = enamel))
                        c.drawPath(aperture, fill(Color.WHITE, shader = edgeLight, stroke = 1.05f))
                        c.drawPath(aperture, fill(Color.WHITE, shader = innerLip, stroke = .89f))
                        c.drawPath(aperture, fill(Color.WHITE, .88f, stroke = .21f))
                    }
                } else {
                    c.concat(matrix)
                    if (i > 0) {
                        c.drawPath(face, fill(Color.WHITE, shader = bevel))
                        if (slices > 1) {
                            c.drawPath(face, fill(0xff160d4c.toInt(), .72f * i / slices))
                            if (i == slices || i == 2) c.drawPath(face, fill(0xffb9f9ff.toInt(), .65f, stroke = .18f))
                        }
                        if (i == slices) c.drawPath(aperture, fill(0xffb6ffff.toInt(), .85f, stroke = .24f))
                    } else {
                        c.drawPath(face, fill(Color.WHITE, shader = enamel))
                        c.drawPath(face, fill(Color.WHITE, shader = edgeLight, stroke = 1.05f))
                        c.drawPath(aperture, fill(Color.WHITE, shader = innerLip, stroke = .89f))
                        c.drawPath(face, fill(Color.WHITE, .88f, stroke = .21f))
                        if (t >= .476f && t <= .744f) {
                            c.save()
                            c.clipPath(face)
                            c.translate(13f + 98f * ramp(t,.476f,.744f), 56f)
                            c.rotate(28f)
                            c.drawRect(-10f, -50f, 10f, 50f, fill(Color.WHITE, .86f, light))
                            c.restore()
                        }
                    }
                }
                c.restore()
            }
            val twinkle = smooth(t, .429f, .588f)
            val starOffscreen = approach == 1f && inkStarPastViewport(unit, halfW, halfH)
            if (twinkle > 0f && dive < .92f && !starOffscreen) {
                c.concat(matrix)
                val size = twinkle + .22f * sin(PI.toFloat() * smooth(t,.51f,.687f))
                c.scale(size, size, 71f, 30f)
                c.save()
                c.translate(-.72f * (1f - approach), .97f * (1f - approach))
                c.drawPath(star, fill(0xff99834c.toInt()))
                c.restore()
                c.drawPath(star, fill(0xffe9ffa6.toInt()))
                c.drawPath(star, fill(Color.WHITE, .8f, stroke = .32f))
            }
            c.restore()
        }
        c.restore()
        return true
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
    private val droplets = Array(4) { k ->
        RadialGradient(-.19f, -.3f, 1.32f,
            intArrayOf(pearl[k], ink[k], 0xff100d35.toInt(), ink[k], pearl[k]),
            floatArrayOf(0f, .23f, .58f, .83f, 1f), Shader.TileMode.CLAMP)
    }
    private val azimuth = FloatArray(count + 1)

    private fun band(c: Canvas, a: Float, b: Float, color: Int, alpha: Float, swirl: Float = 0f) {
        path.rewind()
        path.moveTo(x[0] + a * nx[0], y[0] + a * ny[0])
        for (i in 1..count) {
            val side = a + swirl * azimuth[i]
            path.lineTo(x[i] + side * nx[i], y[i] + side * ny[i])
        }
        for (i in count downTo 0) {
            val side = b + swirl * azimuth[i]
            path.lineTo(x[i] + side * nx[i], y[i] + side * ny[i])
        }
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
                azimuth[i] = sin(9f * along - 8f * p + k) + .31f * cos(19f * along - p * 15f)
                val bulb = smooth(along, .70f, .94f)
                val width = span * (.031f + .004f * k) * sqrt(sin(PI.toFloat() * along).coerceAtLeast(0f)) *
                    (.87f + .24f * sin(11f*along - 7f*p + k) + .10f * sin(21f*along + 3f*p)) *
                    (.73f + .36f * along + bulb * 1.5f)
                val w = width / hypot(dx,dy).coerceAtLeast(.1f)
                nx[i] = -dy * w
                ny[i] = dx * w
            }
            band(c,-1.42f,1.53f,ink[k],fade * .17f,.24f)
            band(c,-1f,1f,ink[k],fade)
            band(c,-.81f,.64f,0xff100c39.toInt(),fade * .82f,.14f)
            band(c,-.99f,-.86f,pearl[k],fade * .65f,.05f)
            band(c,-.56f,-.28f,ink[k],fade * .76f,-.27f)
            band(c,.32f,.93f,pearl[k],fade * .55f,.10f)
            band(c,.53f,.62f,Color.WHITE,fade * .82f,.24f)
            band(c,1.27f,1.31f,pearl[k],fade * .72f,-.38f)
            band(c,-1.65f,-1.61f,pearl[k],fade * .55f,.71f)
            val drop = span * (.029f + .003f * k) * smooth(p, 0f, .32f) * (1f - smooth(p, .59f, .8f))
            if (drop > 0f) {
                c.save()
                c.translate(x[count], y[count])
                c.scale(drop, drop)
                paint.shader = droplets[k]
                paint.alpha = (255f * fade).toInt()
                c.drawCircle(0f, 0f, 1f, paint)
                paint.shader = null
                paint.color = Color.WHITE
                paint.alpha = (210f * fade).toInt()
                c.drawCircle(-.26f, -.39f, .105f, paint)
                c.restore()
            }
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
