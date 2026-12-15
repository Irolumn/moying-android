package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** 液态阻尼果冻三级触控档位：仅形变视觉层，不改变命中区和相邻布局。 */
enum class JellyPressTier(
    val swellX: Float,
    val swellY: Float,
    val dragScale: Float,
    val maxTranslationDp: Float,
    val directionalStretch: Boolean,
    val asyncRebound: Boolean,
    val quickTapImpulseX: Float,
    val quickTapImpulseY: Float,
) {
    /** A 级：完整液态橡皮筋阻尼果冻（首页片源/搜索/外观键，播放器中央播放/锁屏/片头浮钮）。 */
    FULL(
        swellX = 1.085f,
        swellY = 1.050f,
        dragScale = 1.0f,
        maxTranslationDp = 12f,
        directionalStretch = true,
        asyncRebound = true,
        quickTapImpulseX = -1.05f,
        quickTapImpulseY = -0.72f,
    ),
    /** A-compact：吸顶折叠栏子键（保持完整阻尼拉伸但收敛膨胀与位移，避免撞边）。 */
    COMPACT_FULL(
        swellX = 1.050f,
        swellY = 1.030f,
        dragScale = 0.60f,
        maxTranslationDp = 6f,
        directionalStretch = true,
        asyncRebound = true,
        quickTapImpulseX = -0.78f,
        quickTapImpulseY = -0.54f,
    ),
    /** B 级：轻阻尼微压与同步回弹（筛选、播放底栏/选集、片库操作、弹窗按钮）。 */
    LIGHT(
        swellX = 1.028f,
        swellY = 1.018f,
        dragScale = 0.22f,
        maxTranslationDp = 2.0f,
        directionalStretch = false,
        asyncRebound = false,
        quickTapImpulseX = -0.45f,
        quickTapImpulseY = -0.45f,
    ),
}

/** 输入：同一玻璃的按下、移动与释放；输出：仿 iOS 26 液态玻璃的按压膨胀、跟手橡皮筋位移与果冻回弹。 */
@Stable
internal class GlassTouchInteraction(
    private val scope: CoroutineScope,
    private val tier: JellyPressTier = JellyPressTier.FULL,
) {
    var touch by mutableStateOf<Offset?>(null)
        private set
    private var pressOrigin = Offset.Zero
    private var pressStartedAt = 0L
    var pressed by mutableStateOf(false)
        private set
    var contactSequence by mutableIntStateOf(0)
        private set
    private var accepting = false
    @Volatile var clickCancelled: Boolean = false
        private set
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
        contactSequence++
        clickCancelled = false
        pressStartedAt = android.os.SystemClock.uptimeMillis()
        pressOrigin = point
        releaseJob?.cancel()
        release = Animatable(0f)
        offsetJob?.cancel()
        offsetJob = scope.launch { offset.snapTo(Offset.Zero) }
        animatePressure(1f, damping = Theme.NavGlass.PressDownDamping, stiffness = Theme.NavGlass.PressDownStiffness)
        animateJellyScale(targetX = tier.swellX, targetY = tier.swellY, pressDown = true, quickTapImpulse = false)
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

    /** 本轮触摸未被滚动接管或越阈取消时返回 true 并复位；键盘/无障碍点击（无前置触摸取消）始终返回 true。 */
    fun consumeClickAllowed(): Boolean {
        val allowed = !clickCancelled
        clickCancelled = false
        return allowed
    }

    fun clearClickCancelled() {
        clickCancelled = false
    }

    fun cancel() = end(ripple = false, cancelled = true)

    fun end(ripple: Boolean, cancelled: Boolean = false) {
        if (cancelled) clickCancelled = true
        if (!pressed) return
        pressed = false
        val heldMillis = android.os.SystemClock.uptimeMillis() - pressStartedAt
        val quickTap = !cancelled && heldMillis < 120L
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
        if (ripple && !cancelled && accepting) releaseJob = scope.launch {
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
        // A 级采用 X/Y 错相欠阻尼双弹簧；B 级轻阻尼采用同步克制回弹，手感干脆不晃眼。
        val dampingX = if (pressDown) {
            if (tier.asyncRebound) 0.56f else 0.72f
        } else {
            if (tier.asyncRebound) Theme.NavGlass.JellyScaleXDamping else 0.72f
        }
        val stiffnessX = if (pressDown) 780f else {
            if (tier.asyncRebound) Theme.NavGlass.JellyScaleXStiffness else 520f
        }
        val dampingY = if (pressDown) {
            if (tier.asyncRebound) 0.64f else 0.72f
        } else {
            if (tier.asyncRebound) Theme.NavGlass.JellyScaleYDamping else 0.72f
        }
        val stiffnessY = if (pressDown) {
            if (tier.asyncRebound) 680f else 780f
        } else {
            if (tier.asyncRebound) Theme.NavGlass.JellyScaleYStiffness else 520f
        }
        val initVx = if (!pressDown && quickTapImpulse) tier.quickTapImpulseX else ax.velocity
        val initVy = if (!pressDown && quickTapImpulse) tier.quickTapImpulseY else ay.velocity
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
        clickCancelled = false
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
 * 按档位施加按压微胀、跟手 tanh 橡皮筋位移、定向拉伸（A 级）与阻尼果冻回弹。
 */
internal fun Modifier.liquidGlassJelly(
    interaction: GlassTouchInteraction,
    tier: JellyPressTier = JellyPressTier.FULL,
    swellScale: Float = 1f,
    reducedMotion: Boolean = false,
): Modifier = if (reducedMotion) this else graphicsLayer {
    val w = size.width.coerceAtLeast(1f)
    val h = size.height.coerceAtLeast(1f)
    val maxOffset = minOf(w, h)
    val maxDim = maxOf(w, h)
    val maxTranslatePx = tier.maxTranslationDp.dp.toPx()
    val offset = interaction.dragOffset
    val rawTx = maxOffset * tanh(0.135f * tier.dragScale * offset.x / maxOffset)
    val rawTy = maxOffset * tanh(0.135f * tier.dragScale * offset.y / maxOffset)
    translationX = rawTx.coerceIn(-maxTranslatePx, maxTranslatePx)
    translationY = rawTy.coerceIn(-maxTranslatePx, maxTranslatePx)
    val baseX = 1f + (interaction.jellyScaleX - 1f) * swellScale
    val baseY = 1f + (interaction.jellyScaleY - 1f) * swellScale
    if (tier.directionalStretch) {
        val maxDragStretch = (9.dp.toPx() / h).coerceIn(0.05f, 0.18f) * swellScale * tier.dragScale
        val angle = atan2(offset.y, offset.x)
        val stretchX = maxDragStretch * abs(cos(angle) * offset.x / maxDim) * (w / h).coerceAtMost(1f)
        val stretchY = maxDragStretch * abs(sin(angle) * offset.y / maxDim) * (h / w).coerceAtMost(1f)
        scaleX = (baseX + stretchX - stretchY * 0.42f).coerceIn(0.84f, 1.26f)
        scaleY = (baseY + stretchY - stretchX * 0.42f).coerceIn(0.84f, 1.26f)
    } else {
        scaleX = baseX.coerceIn(0.94f, 1.08f)
        scaleY = baseY.coerceIn(0.94f, 1.08f)
    }
}

/** 当前子树是否已由外层液态玻璃容器统一承接按压形变与手势取消（避免内层 hapticClickable 二次压扁）。 */
internal val LocalGlassTouchInteraction = compositionLocalOf<GlassTouchInteraction?> { null }

/** 面向非玻璃容器按钮的轻量阻尼果冻修饰符（纯图形层形变，零着色器开销，不改变命中区）。 */
@Composable
internal fun Modifier.dampedJellyPress(
    tier: JellyPressTier = JellyPressTier.LIGHT,
    enabled: Boolean = true,
    cancelOnDrag: Boolean = true,
): Modifier {
    val reducedMotion = LocalReducedMotion.current
    if (!enabled || reducedMotion) return this
    val interaction = rememberGlassTouchInteraction(enabled = true, tier = tier)
    return this
        .observeGlassTouch(interaction, cancelOnDrag = cancelOnDrag)
        .liquidGlassJelly(interaction, tier = tier, swellScale = 1f, reducedMotion = false)
}

/** 阻尼果冻形变与点击同源绑定：单一形变来源、无内层二次压扁，越阈拖动或滚动接管后自动同步取消点击。 */
@Composable
internal fun Modifier.dampedJellyClickable(
    tier: JellyPressTier = JellyPressTier.LIGHT,
    enabled: Boolean = true,
    cancelOnDrag: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape? = null,
    onClick: () -> Unit,
): Modifier {
    val reducedMotion = LocalReducedMotion.current
    val interaction = rememberGlassTouchInteraction(enabled = enabled, tier = tier)
    val base = this
        .then(if (enabled) Modifier.observeGlassTouch(interaction, cancelOnDrag = cancelOnDrag) else Modifier)
        .then(
            if (enabled && !reducedMotion) Modifier.liquidGlassJelly(interaction, tier = tier, swellScale = 1f, reducedMotion = false)
            else Modifier,
        )
        .then(if (shape != null) Modifier.clip(shape) else Modifier)
    return base.hapticClickableWithTouch(enabled = enabled, touchOwner = interaction, onClick = onClick)
}

/** 输入：响应开关与阻尼档位；输出：随页面与既有窗口 Lifecycle 清理的共享触摸状态，无新依赖。 */
@Composable
internal fun rememberGlassTouchInteraction(
    enabled: Boolean = true,
    tier: JellyPressTier = JellyPressTier.FULL,
): GlassTouchInteraction {
    val scope = rememberCoroutineScope()
    val state = remember(scope, tier) { GlassTouchInteraction(scope, tier) }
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
                        if (!dragCancelled) {
                            state.end(ripple = contact?.previousPressed == true, cancelled = false)
                        } else {
                            // Final 阶段晚于 clickable 的 Main 阶段；若用户拖出按钮外抬手未触发点击，顺手复位以免影响后续键盘/无障碍点击。
                            state.clearClickCancelled()
                        }
                        tracked = null
                    } else if (!cancelOnDrag) {
                        state.moveTouch(contact.position)
                    } else if (!dragCancelled) {
                        val consumedMovement = contact.isConsumed && contact.position != contact.previousPosition
                        val distSq = (contact.position - pressOrigin).getDistanceSquared()
                        if (consumedMovement) {
                            // 父滚动容器已接管滑屏：无冲量柔和回弹并同步取消本轮点击，绝不生硬 reset 闪跳。
                            dragCancelled = true
                            state.cancel()
                        } else {
                            // 未被滚动接管前每帧更新跟手阻尼位移，让滚动容器内的顶栏按钮也能享受完整阻尼果冻感。
                            state.moveTouch(contact.position)
                            if (distSq > touchSlopSquared * 3.2f) {
                                dragCancelled = true
                                state.cancel()
                            }
                        }
                    }
                }
            }
        }
    } finally {
        state.end(ripple = false, cancelled = true)
        state.clearClickCancelled()
    }
}
