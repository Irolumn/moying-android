package com.moying.app

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first

private const val SamplePeriodMicros = 20_000
private const val GravityFilterWeight = 0.62f
private const val AccelerationFilterWeight = 0.24f
private const val BaseLightWeight = 0.30f
private const val TiltLightWeight = 0.85f
private const val VirtualLightZ = 0.80f
private const val SmoothingTauSeconds = 0.075f
private const val WakeThreshold = 0.004f
private const val SettleThreshold = 0.0015f
private const val SettleHoldNanos = 100_000_000L
private const val MaxFrameDeltaSeconds = 0.05f
private val DefaultLightDirection = Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY)
private val DefaultGlassLight = mutableStateOf(DefaultLightDirection)

internal val LocalGlassLight = staticCompositionLocalOf<State<Offset>> { DefaultGlassLight }

internal fun glassLightDirection(angle: Float): Offset {
    if (!angle.isFinite()) return DefaultLightDirection
    val radians = Math.toRadians(angle.toDouble())
    return Offset(cos(radians).toFloat(), sin(radians).toFloat())
}

/** 将传感器连续光向量量化到离散步长，防止无外置高光层时每帧击穿 RenderEffect 缓存。 */
internal fun quantizeGlassLight(raw: Offset, step: Float = 0.01f): Offset {
    if (!raw.x.isFinite() || !raw.y.isFinite() || step <= 0f) return DefaultLightDirection
    val inv = 1f / step
    return Offset(
        kotlin.math.round(raw.x * inv) / inv,
        kotlin.math.round(raw.y * inv) / inv,
    )
}

/**
 * 3D 虚拟光源向屏幕 XY 平面的连续投影：保留 Z 分量压制，
 * 手机跨过平放或与基准光反向时投影长度自然趋零再向另一侧平滑展开，彻底消除 180° 翻转奇点。
 */
internal fun projectTiltVectorToLight(v: Offset): Offset {
    val len = sqrt(v.x * v.x + v.y * v.y + VirtualLightZ * VirtualLightZ)
    return if (len > 1e-4f) Offset(v.x / len, v.y / len) else Offset.Zero
}

/** 仅在前台监听重力传感器，并以屏幕刷新率连续平滑输出无奇点 3D 投影光向量；静止收敛后自动休眠停帧。 */
@Composable
internal fun rememberGlassLight(
    followTilt: Boolean,
    fixedAngle: Float,
    updatesPaused: () -> Boolean,
): State<Offset> {
    val view = LocalView.current
    val enabled by rememberUpdatedState(followTilt)
    val fixedDirection by rememberUpdatedState(glassLightDirection(fixedAngle))
    val paused by rememberUpdatedState(updatesPaused)
    val initialV = remember { fixedDirection * 0.95f }
    val tiltDirection = remember { mutableStateOf(projectTiltVectorToLight(initialV)) }
    val wakeChannel = remember { Channel<Unit>(Channel.CONFLATED) }
    val tracker = remember {
        object {
            @Volatile var targetV: Offset = initialV
            @Volatile var currentV: Offset = initialV
            @Volatile var resetClock: Boolean = true
        }
    }

    LaunchedEffect(view, followTilt) {
        if (!followTilt) return@LaunchedEffect
        tracker.resetClock = true
        wakeChannel.trySend(Unit)
        while (true) {
            wakeChannel.receive()
            var lastFrameNanos = 0L
            var settledNanos = 0L
            while (true) {
                if (paused()) {
                    // 滚动期间只等状态变化，传感器继续保留最新方向。恢复后从当前光向平滑过渡。
                    snapshotFlow { paused() }.first { !it }
                    lastFrameNanos = 0L
                    settledNanos = 0L
                }
                val frameNanos = withFrameNanos { it }
                if (paused()) continue
                if (tracker.resetClock) {
                    tracker.resetClock = false
                    lastFrameNanos = frameNanos
                    continue
                }
                val dtNanos = if (lastFrameNanos == 0L) 0L else (frameNanos - lastFrameNanos).coerceAtLeast(0L)
                lastFrameNanos = frameNanos
                val dtSeconds = (dtNanos / 1_000_000_000f).coerceIn(0f, MaxFrameDeltaSeconds)
                val target = tracker.targetV
                val current = tracker.currentV
                val next = if (dtSeconds > 0f) {
                    val alpha = 1f - exp(-dtSeconds / SmoothingTauSeconds)
                    current + (target - current) * alpha
                } else current
                tracker.currentV = next
                tiltDirection.value = projectTiltVectorToLight(next)
                val errSq = (target - next).getDistanceSquared()
                if (errSq < SettleThreshold * SettleThreshold) {
                    settledNanos += dtNanos
                    if (settledNanos >= SettleHoldNanos) break
                } else {
                    settledNanos = 0L
                }
            }
        }
    }

    DisposableEffect(view, followTilt) {
        if (!followTilt) return@DisposableEffect onDispose { }
        val lifecycle = view.findViewTreeLifecycleOwner()?.lifecycle
            ?: return@DisposableEffect onDispose { }
        val manager = view.context.getSystemService(SensorManager::class.java)
            ?: return@DisposableEffect onDispose { }
        val sensors = listOfNotNull(
            manager.getDefaultSensor(Sensor.TYPE_GRAVITY),
            manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER),
        )
        var listening = false
        var smoothedQ: Offset? = null
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (!listening) return
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return
                val mag = sqrt(x * x + y * y + z * z)
                if (mag < 1f) return
                val gx = x / mag
                val gy = y / mag
                // 传感器基于设备自然坐标系（Y 向上），先映射到当前屏幕显示坐标系（Y 向下）再平滑。
                val displayQ = when (view.display?.rotation) {
                    Surface.ROTATION_90 -> Offset(gy, gx)
                    Surface.ROTATION_180 -> Offset(-gx, gy)
                    Surface.ROTATION_270 -> Offset(-gy, -gx)
                    else -> Offset(gx, -gy)
                }
                val weight = if (event.sensor.type == Sensor.TYPE_GRAVITY) GravityFilterWeight else AccelerationFilterWeight
                val filtered = smoothedQ?.let { it + (displayQ - it) * weight } ?: displayQ
                smoothedQ = filtered
                val nextTarget = fixedDirection * BaseLightWeight + filtered * TiltLightWeight
                tracker.targetV = nextTarget
                if ((nextTarget - tracker.currentV).getDistanceSquared() >= WakeThreshold * WakeThreshold) {
                    wakeChannel.trySend(Unit)
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        fun stop() {
            if (listening) manager.unregisterListener(listener)
            listening = false
            smoothedQ = null
            tracker.resetClock = true
        }
        fun updateRegistration() {
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                if (!listening) {
                    tracker.resetClock = true
                    listening = sensors.any { manager.registerListener(listener, it, SamplePeriodMicros) }
                }
            } else stop()
        }
        val observer = LifecycleEventObserver { _, _ -> updateRegistration() }
        lifecycle.addObserver(observer)
        updateRegistration()
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
        }
    }

    return remember {
        derivedStateOf { if (enabled) tiltDirection.value else fixedDirection }
    }
}
