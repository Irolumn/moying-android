package com.moying.app

import android.os.SystemClock
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import kotlinx.coroutines.launch

/** 交互节奏参数，不属于视觉主题；统一防止同一操作或高速拖动产生重复震动。 */
private object InteractionHapticTiming {
    const val TapMillis = 45L
    const val DetentMillis = 55L
    const val ConfirmMillis = 70L
    const val BoundaryMillis = 140L
    const val HoldMillis = 80L
}

val LocalInteractionHaptics = staticCompositionLocalOf { InteractionHaptics(null) }

/** 输入：当前窗口；输出：共享节流的系统交互触感，遵守系统设置与设备能力。 */
@Composable
fun rememberInteractionHaptics(): InteractionHaptics {
    val view = LocalView.current
    return remember(view) { InteractionHaptics(view) }
}

/**
 * 输入：按键是否可用与是否启用内层按压缩放；
 * 若外层已由液态玻璃或 dampedJellyClickable 统一承接形变，自动切为纯点击模式（避免双重形变并同步越阈取消点击）。
 */
@Composable
fun Modifier.hapticClickable(
    enabled: Boolean = true,
    pressScale: Boolean = true,
    onClick: () -> Unit,
): Modifier = hapticClickableInternal(enabled = enabled, pressScale = pressScale, touchOwner = null, onClick = onClick)

@Composable
internal fun Modifier.hapticClickableWithTouch(
    enabled: Boolean = true,
    touchOwner: GlassTouchInteraction?,
    onClick: () -> Unit,
): Modifier = hapticClickableInternal(enabled = enabled, pressScale = false, touchOwner = touchOwner, onClick = onClick)

@Composable
private fun Modifier.hapticClickableInternal(
    enabled: Boolean,
    pressScale: Boolean,
    touchOwner: GlassTouchInteraction?,
    onClick: () -> Unit,
): Modifier {
    val feedback = LocalInteractionHaptics.current
    val externalTouch = touchOwner ?: LocalGlassTouchInteraction.current
    val useInternalScale = pressScale && externalTouch == null
    val interactionSource = remember { MutableInteractionSource() }
    val clickModifier = clickable(interactionSource = interactionSource, indication = null, enabled = enabled) {
        if (externalTouch == null || externalTouch.consumeClickAllowed()) {
            feedback.tap()
            onClick()
        }
    }
    if (!useInternalScale) return clickModifier
    val reduced = LocalReducedMotion.current
    val pressed by interactionSource.collectIsPressedAsState()
    val scaleXAnim = remember { Animatable(1f) }
    val scaleYAnim = remember { Animatable(1f) }
    var pressedAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(pressed, enabled, reduced) {
        if (!enabled) {
            scaleXAnim.snapTo(1f)
            scaleYAnim.snapTo(1f)
            return@LaunchedEffect
        }
        if (reduced) {
            val target = if (pressed) 0.985f else 1f
            launch { scaleXAnim.animateTo(target, AppleMotion.floatSmooth(reduced = true)) }
            launch { scaleYAnim.animateTo(target, AppleMotion.floatSmooth(reduced = true)) }
            return@LaunchedEffect
        }
        if (pressed) {
            pressedAt = SystemClock.uptimeMillis()
            // 统一克制等比微沉（0.975x），避免长条列表卡与按钮出现诡异的横向压扁形变。
            launch { scaleXAnim.animateTo(0.975f, spring(dampingRatio = 0.78f, stiffness = 860f)) }
            launch { scaleYAnim.animateTo(0.975f, spring(dampingRatio = 0.78f, stiffness = 860f)) }
        } else if (pressedAt != 0L) {
            launch { scaleXAnim.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 440f)) }
            launch { scaleYAnim.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 440f)) }
        }
    }
    return clickModifier.graphicsLayer {
        scaleX = if (enabled) scaleXAnim.value else 1f
        scaleY = if (enabled) scaleYAnim.value else 1f
    }
}

/** 独立分通道触觉节流器（纯函数逻辑，便于单测），避免前序 tap() 吞掉后续 detent()/confirm()。 */
internal class HapticThrottleState {
    private val lastByChannel = LongArray(5) { Long.MIN_VALUE }

    fun tryAcquire(channel: Int, nowMillis: Long, minimumIntervalMillis: Long): Boolean {
        val prev = lastByChannel[channel]
        if (prev != Long.MIN_VALUE && nowMillis - prev < minimumIntervalMillis) return false
        lastByChannel[channel] = nowMillis
        return true
    }
}

class InteractionHaptics internal constructor(private val view: View?) {
    private val throttle = HapticThrottleState()

    /** 输入：一次有效按键；输出：短促点击触感，不强制打开已被用户关闭的系统触感。 */
    fun tap() = pulse(0, HapticFeedbackConstantsCompat.VIRTUAL_KEY, InteractionHapticTiming.TapMillis)

    /** 输入：跨过一个离散选项；输出：轻刻度，兼容旧系统的 CLOCK_TICK。 */
    fun detent() = pulse(1, HapticFeedbackConstantsCompat.SEGMENT_TICK, InteractionHapticTiming.DetentMillis)

    /** 输入：松手吸附并确认新选项；输出：确认触感，独立通道不被 tap 吞掉。 */
    fun confirm() = pulse(2, HapticFeedbackConstantsCompat.CONFIRM, InteractionHapticTiming.ConfirmMillis)

    /** 输入：一次手势首次到达阻尼边界；输出：轻触边界，不使用失败/长按重震。 */
    fun boundary() = pulse(3, HapticFeedbackConstantsCompat.CLOCK_TICK, InteractionHapticTiming.BoundaryMillis)

    /** 输入：长按三倍速已生效；输出：一次长按确认触感，遵守系统触感设置。 */
    fun hold() = pulse(4, HapticFeedbackConstantsCompat.LONG_PRESS, InteractionHapticTiming.HoldMillis)

    private fun pulse(channel: Int, feedback: Int, minimumInterval: Long) {
        val target = view ?: return
        if (!target.isAttachedToWindow || !target.hasWindowFocus() || !target.isHapticFeedbackEnabled) return
        val now = SystemClock.uptimeMillis()
        if (!throttle.tryAcquire(channel, now, minimumInterval)) return
        runCatching { ViewCompat.performHapticFeedback(target, feedback) }
    }
}

