package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tanh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 输入：同一玻璃的按下、移动与释放；输出：仿 iOS 26 液态玻璃的按压膨胀、跟手橡皮筋位移与 X/Y 异步果冻回弹。 */
@Stable
internal class GlassTouchInteraction(private val scope: CoroutineScope) {
    var touch by mutableStateOf<Offset?>(null)
        private set
    private var pressOrigin = Offset.Zero
    private var pressStartedAt = 0L
    private var pressed = false
    private var accepting = false
    private var pressure by mutableStateOf(Animatable(0f))
    private var release by mutableStateOf(Animatable(0f))
    private var offset by mutableStateOf(Animatable(Offset.Zero, Offset.VectorConverter))
    private var scaleXAnim by mutableStateOf(Animatable(1f))
    private var scaleYAnim by mutableStateOf(Animatable(1f))
    private var pressureJob: Job? = null
    private var releaseJob: Job? = null
    private var offsetJob: Job? = null
    private var scaleXJob: Job? = null
    private var scaleYJob: Job? = null
    val pressProgress: Float get() = pressure.value
    val releaseProgress: Float get() = release.value
    val dragOffset: Offset get() = offset.value
    val jellyScaleX: Float get() = scaleXAnim.value
    val jellyScaleY: Float get() = scaleYAnim.value

    fun setActive(value: Boolean) {
        accepting = value
        if (!value) reset()
    }

    fun contact(point: Offset) {
        if (!accepting) return
        touch = point
        if (pressed) {
            val delta = point - pressOrigin
            offsetJob?.cancel()
            offsetJob = scope.launch { offset.snapTo(delta) }
            return
        }
        pressed = true
        pressStartedAt = android.os.SystemClock.uptimeMillis()
        pressOrigin = point
        releaseJob?.cancel()
        release = Animatable(0f)
        offsetJob?.cancel()
        offsetJob = scope.launch { offset.snapTo(Offset.Zero) }
        animatePressure(1f, damping = Theme.NavGlass.PressDownDamping, stiffness = Theme.NavGlass.PressDownStiffness)
        animateJellyScale(targetX = 1.085f, targetY = 1.05f, pressDown = true, quickTapImpulse = false)
    }

    fun moveTouch(point: Offset) {
        if (!accepting) return
        touch = point
        if (pressed) {
            val delta = point - pressOrigin
            offsetJob?.cancel()
            offsetJob = scope.launch { offset.snapTo(delta) }
        }
    }

    fun end(ripple: Boolean) {
        if (!pressed) return
        pressed = false
        val heldMillis = android.os.SystemClock.uptimeMillis() - pressStartedAt
        val quickTap = heldMillis < 120L
        animatePressure(0f, damping = Theme.NavGlass.PressDamping, stiffness = Theme.NavGlass.PressStiffness)
        animateJellyScale(targetX = 1f, targetY = 1f, pressDown = false, quickTapImpulse = quickTap)
        offsetJob?.cancel()
        val currentOffset = offset
        offsetJob = scope.launch {
            currentOffset.animateTo(
                Offset.Zero,
                spring(dampingRatio = Theme.NavGlass.JellyOffsetDamping, stiffness = Theme.NavGlass.JellyOffsetStiffness),
            )
        }
        releaseJob?.cancel()
        val animation = Animatable(0f)
        release = animation
        if (ripple && accepting) releaseJob = scope.launch {
            animation.animateTo(1f, tween(Theme.Motion.GlassReleaseMillis, easing = LinearEasing))
            animation.snapTo(0f)
        }
    }

    private fun animatePressure(target: Float, damping: Float, stiffness: Float) {
        val animation = pressure
        val velocity = animation.velocity
        pressureJob?.cancel()
        pressureJob = scope.launch {
            animation.animateTo(target, spring(damping, stiffness), initialVelocity = velocity)
        }
    }

    private fun animateJellyScale(targetX: Float, targetY: Float, pressDown: Boolean, quickTapImpulse: Boolean) {
        val ax = scaleXAnim
        val ay = scaleYAnim
        scaleXJob?.cancel()
        scaleYJob?.cancel()
        // X/Y 故意采用错相欠阻尼双弹簧；快速轻点松手时注入反向初速度，确保短按也有肉眼可见的水滴果冻回弹。
        val dampingX = if (pressDown) 0.56f else Theme.NavGlass.JellyScaleXDamping
        val stiffnessX = if (pressDown) 780f else Theme.NavGlass.JellyScaleXStiffness
        val dampingY = if (pressDown) 0.64f else Theme.NavGlass.JellyScaleYDamping
        val stiffnessY = if (pressDown) 680f else Theme.NavGlass.JellyScaleYStiffness
        val initVx = if (!pressDown && quickTapImpulse) -1.05f else ax.velocity
        val initVy = if (!pressDown && quickTapImpulse) -0.72f else ay.velocity
        scaleXJob = scope.launch { ax.animateTo(targetX, spring(dampingX, stiffnessX), initialVelocity = initVx) }
        scaleYJob = scope.launch { ay.animateTo(targetY, spring(dampingY, stiffnessY), initialVelocity = initVy) }
    }

    /** 输入：停止/销毁；输出：立即归零并取消任务，后台不会保留帧动画。 */
    fun reset() {
        pressureJob?.cancel()
        releaseJob?.cancel()
        offsetJob?.cancel()
        scaleXJob?.cancel()
        scaleYJob?.cancel()
        pressureJob = null
        releaseJob = null
        offsetJob = null
        scaleXJob = null
        scaleYJob = null
        pressed = false
        pressOrigin = Offset.Zero
        touch = null
        pressure = Animatable(0f)
        release = Animatable(0f)
        offset = Animatable(Offset.Zero, Offset.VectorConverter)
        scaleXAnim = Animatable(1f)
        scaleYAnim = Animatable(1f)
    }
}

/**
 * 仿 Kyant0/AndroidLiquidGlass LiquidButton 与 iOS 26 液态玻璃的 Q 弹形变层：
 * 按下水滴微胀、跟手微拖按角度定向拉伸（tanh 橡皮筋位移 + 交叉轴体积守恒压缩）、松手 X/Y 异步果冻回弹。
 */
internal fun Modifier.liquidGlassJelly(
    interaction: GlassTouchInteraction,
    swellScale: Float = 1f,
    reducedMotion: Boolean = false,
): Modifier = if (reducedMotion) this else graphicsLayer {
    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    val maxOffset = minOf(w, h)
    val maxDim = maxOf(w, h)
    val offset = interaction.dragOffset
    translationX = maxOffset * tanh(0.135f * offset.x / maxOffset)
    translationY = maxOffset * tanh(0.135f * offset.y / maxOffset)
    val maxDragStretch = (9.dp.toPx() / h).coerceIn(0.05f, 0.18f) * swellScale
    val angle = atan2(offset.y, offset.x)
    val stretchX = maxDragStretch * abs(cos(angle) * offset.x / maxDim) * (w / h).coerceAtMost(1f)
    val stretchY = maxDragStretch * abs(sin(angle) * offset.y / maxDim) * (h / w).coerceAtMost(1f)
    val baseX = 1f + (interaction.jellyScaleX - 1f) * swellScale
    val baseY = 1f + (interaction.jellyScaleY - 1f) * swellScale
    scaleX = (baseX + stretchX - stretchY * 0.42f).coerceIn(0.84f, 1.26f)
    scaleY = (baseY + stretchY - stretchX * 0.42f).coerceIn(0.84f, 1.26f)
}

/** 输入：响应开关；输出：随页面与既有窗口 Lifecycle 清理的共享触摸状态，无新依赖。 */
@Composable
internal fun rememberGlassTouchInteraction(enabled: Boolean = true): GlassTouchInteraction {
    val scope = rememberCoroutineScope()
    val state = remember(scope) { GlassTouchInteraction(scope) }
    val view = LocalView.current
    DisposableEffect(state, view, enabled) {
        val lifecycle = view.findViewTreeLifecycleOwner()?.lifecycle
        val observer = LifecycleEventObserver { _, _ ->
            state.setActive(enabled && lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false)
        }
        lifecycle?.addObserver(observer)
        state.setActive(enabled && lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false)
        onDispose {
            lifecycle?.removeObserver(observer)
            state.setActive(false)
        }
    }
    return state
}

/** Observes the primary pointer without consuming taps or scrolls. */
internal fun Modifier.observeGlassTouch(
    state: GlassTouchInteraction,
    cancelOnDrag: Boolean = false,
): Modifier = pointerInput(state, cancelOnDrag) {
    var tracked: PointerId? = null
    var pressOrigin = Offset.Zero
    var dragCancelled = false
    // In Final, the scroll parent has already had a chance to consume movement.
    val pass = if (cancelOnDrag) PointerEventPass.Final else PointerEventPass.Initial
    val touchSlopSquared = viewConfiguration.touchSlop.let { it * it }
    try {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(pass)
                val id = tracked
                if (id == null) {
                    event.changes.firstOrNull { it.changedToDownIgnoreConsumed() }?.let {
                        tracked = it.id
                        pressOrigin = it.position
                        dragCancelled = false
                        state.contact(it.position)
                    }
                } else {
                    val contact = event.changes.firstOrNull { it.id == id }
                    if (contact == null || !contact.pressed) {
                        state.end(ripple = !dragCancelled && contact?.previousPressed == true)
                        tracked = null
                    } else if (!cancelOnDrag) {
                        state.contact(contact.position)
                    } else if (!dragCancelled) {
                        val consumedMovement = contact.isConsumed && contact.position != contact.previousPosition
                        if (consumedMovement || (contact.position - pressOrigin).getDistanceSquared() > touchSlopSquared) {
                            // Keep tracking until UP, but stop rebinding the press shader during a drag.
                            dragCancelled = true
                            state.reset()
                        }
                    }
                }
            }
        }
    } finally {
        state.end(ripple = false)
    }
}
