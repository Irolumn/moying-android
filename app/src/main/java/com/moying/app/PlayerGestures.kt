package com.moying.app

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewTreeObserver
import android.view.ViewConfiguration as AndroidViewConfiguration
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlin.math.abs
import kotlin.math.roundToInt

/** 手势行为参数，与界面视觉参数分开。 */
private object GestureTuning {
    const val SeekWindowMillis = 120_000L
    const val FullRange = 1f
    const val HalfWidth = .5f
    const val MinimumBrightness = .02f
    const val MaxNightDimAlpha = .62f
    const val HoldSpeedStepDp = 56f
    const val HoldLockDragUpDp = 64f
    const val SystemBrightnessMaximum = 255f
    const val DefaultSystemBrightness = 128
    const val Percent = 100
}

/** 长按倍速状态下左右滑动切换 2× / 3× / 4× 挡位。 */
internal fun resolveHoldSpeedFromDrag(baseSpeed: Float, dragDxDp: Float): Float {
    val options = Playback.HoldSpeedOptions
    val baseIdx = options.indexOfFirst { abs(it - baseSpeed) < 0.05f }.takeIf { it >= 0 } ?: 1
    val stepDelta = (dragDxDp / GestureTuning.HoldSpeedStepDp).toInt()
    val targetIdx = (baseIdx + stepDelta).coerceIn(0, options.lastIndex)
    return options[targetIdx]
}

/**
 * 亮度连续下拉至最低系统亮度（2%）后无缝进入「暗夜柔光护眼遮罩」：
 * 返回 (screenBrightness [0.02..1.0], nightDimAlpha [0.0..0.62])。
 */
internal fun resolveBrightnessAndNightDim(rawLevel: Float): Pair<Float, Float> {
    if (rawLevel >= GestureTuning.MinimumBrightness) {
        return rawLevel.coerceIn(GestureTuning.MinimumBrightness, GestureTuning.FullRange) to 0f
    }
    val extraDrop = (GestureTuning.MinimumBrightness - rawLevel).coerceAtLeast(0f)
    val dim = extraDrop.coerceIn(0f, GestureTuning.MaxNightDimAlpha)
    return GestureTuning.MinimumBrightness to dim
}

enum class GestureFeedbackKind { TEXT, SEEK, BRIGHTNESS, VOLUME, HOLD_SPEED }

data class GestureFeedback(
    val text: String,
    val kind: GestureFeedbackKind = GestureFeedbackKind.TEXT,
    val progress: Float? = null,
    val cancelled: Boolean = false,
    val boosted: Boolean = false,
)

private class PendingGestureTap(val position: Offset, val upTime: Long) {
    var dispatch: Runnable? = null
}

private fun formatSpeedLabel(speed: Float): String =
    if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()

/** 输入：播放接口及回调；输出：延迟单击、双击任意位置暂停或播放、可配长按倍速、亮度/音量/进度上滑取消与双指捏合铺满。 */
@Composable
fun PlayerGestures(
    controller: PlayerController,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onSeek: (Long) -> Unit,
    onActive: (Boolean) -> Unit,
    onFeedback: (GestureFeedback?) -> Unit,
    modifier: Modifier = Modifier,
    holdSpeed: Float = Playback.HoldSpeed,
    locked: Boolean = false,
    onPinchZoom: ((Boolean) -> Unit)? = null,
    onHoldSpeedChanged: (Boolean) -> Unit = {},
    onLockedTap: ((tapOnRightSide: Boolean) -> Unit)? = null,
    onLockHoldSpeed: ((Float) -> Unit)? = null,
    nightDimAlpha: Float = 0f,
    onNightDimChange: ((Float) -> Unit)? = null,
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val haptics = LocalInteractionHaptics.current
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val cancelSeekDragPx = with(density) { 64.dp.toPx() }
    val pinchThresholdPx = with(density) { 32.dp.toPx() }
    val windowFocus = remember(hostView) { GestureWindowFocus(hostView.hasWindowFocus()) }
    val window = remember(context) { context.activity()?.window }
    val audio = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val doubleTapSlop = remember(context) { AndroidViewConfiguration.get(context).scaledDoubleTapSlop.toFloat() }
    var gestureSize by remember { mutableStateOf(IntSize.Zero) }
    var layerBoundsInWindow by remember { mutableStateOf(Rect.Zero) }
    val latestTap by rememberUpdatedState(onTap)
    val latestDoubleTap by rememberUpdatedState(onDoubleTap)
    val latestHoldSpeedValue by rememberUpdatedState(holdSpeed)
    val latestLocked by rememberUpdatedState(locked)
    val latestPinchZoom by rememberUpdatedState(onPinchZoom)
    val latestSeek by rememberUpdatedState(onSeek)
    val latestActive by rememberUpdatedState(onActive)
    val latestFeedback by rememberUpdatedState(onFeedback)
    val latestHoldSpeed by rememberUpdatedState(onHoldSpeedChanged)
    val latestLockedTap by rememberUpdatedState(onLockedTap)
    val latestLockHoldSpeed by rememberUpdatedState(onLockHoldSpeed)
    val latestNightDim by rememberUpdatedState(nightDimAlpha)
    val latestNightDimChange by rememberUpdatedState(onNightDimChange)
    DisposableEffect(hostView, windowFocus) {
        val observer = hostView.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener(windowFocus::update)
        observer.addOnWindowFocusChangeListener(listener)
        windowFocus.update(hostView.hasWindowFocus())
        onDispose {
            val currentObserver = if (observer.isAlive) observer else hostView.viewTreeObserver
            if (currentObserver.isAlive) currentObserver.removeOnWindowFocusChangeListener(listener)
            windowFocus.dispose()
        }
    }
    DisposableEffect(window) {
        val original = window?.attributes?.screenBrightness
        onDispose {
            if (original != null) window?.let { target -> target.attributes = target.attributes.apply { screenBrightness = original } }
        }
    }
    Box(modifier.semantics {
        contentDescription = "播放画面，单击显示或隐藏控制栏，双击任意位置暂停或播放，长按临时倍速，左侧调亮度，右侧调音量，横滑调进度上滑取消，双指缩放画面"
    }.onGloballyPositioned { layerBoundsInWindow = it.boundsInWindow() }
    .onSizeChanged { gestureSize = it }.pointerInput(
        controller, window, audio, doubleTapSlop, gestureSize, hostView, windowFocus.hasFocus, windowFocus.revision,
        configuration.screenWidthDp, configuration.screenHeightDp,
    ) {
        if (!windowFocus.hasFocus || !hostView.hasWindowFocus()) return@pointerInput
        val inputJob = currentCoroutineContext()[Job]
        val cancelForFocusLoss: () -> Unit = { inputJob?.cancel() }
        val handler = Handler(Looper.getMainLooper())
        val pendingTaps = mutableListOf<PendingGestureTap>()
        val doubleTapTimeout = viewConfiguration.doubleTapTimeoutMillis
        val doubleTapMinTime = viewConfiguration.doubleTapMinTimeMillis

        /** 输入：短按记录；输出：在系统双击窗口结束后才发出单击。 */
        fun queueTap(tap: PendingGestureTap) {
            val dispatch = Runnable {
                if (pendingTaps.remove(tap) && windowFocus.hasFocus && hostView.hasWindowFocus()) latestTap()
            }
            tap.dispatch = dispatch
            pendingTaps += tap
            val delay = (tap.upTime + doubleTapTimeout - SystemClock.uptimeMillis()).coerceAtLeast(0L)
            handler.postDelayed(dispatch, delay)
        }

        /** 输入：新一轮按下；输出：暂挂所有单击，避免第二次按住期间先触发显隐。 */
        fun suspendPendingTaps(): MutableList<PendingGestureTap> {
            val suspended = pendingTaps.toMutableList()
            suspended.forEach { it.dispatch?.let(handler::removeCallbacks) }
            pendingTaps.clear()
            return suspended
        }

        windowFocus.bindCancellation(cancelForFocusLoss)
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val previousTaps = suspendPendingTaps()
                val start = down.position
                // 起手即判断系统区，整次让行；不能先调整亮度/音量，再等待系统取消。
                if (down.isConsumed || !windowFocus.hasFocus || !hostView.hasWindowFocus() ||
                    currentEvent.changes.any { it.id != down.id && (it.pressed || it.previousPressed) } ||
                    isSystemGestureStart(hostView, layerBoundsInWindow, start)
                ) return@awaitEachGesture

                // 锁屏状态下只响应单击唤出解锁按钮（记忆左右点击侧方便单手解锁），彻底屏蔽拖拽、双击与长按误触。
                if (latestLocked) {
                    previousTaps.clear()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            if ((change.position - start).getDistance() <= viewConfiguration.touchSlop) {
                                val tappedRight = size.width > 0 && start.x >= size.width * GestureTuning.HalfWidth
                                latestLockedTap?.invoke(tappedRight) ?: latestTap()
                            }
                            break
                        }
                    }
                    return@awaitEachGesture
                }

                val startPosition = controller.getPosition()
                val duration = controller.getDuration()
                val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val initialSysVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, maxVolume)
                val initialBoost = clampVolumeBoost(controller.volumeBoost)
                val boostControlledByGesture = initialSysVolume >= maxVolume
                val startVolume = initialSysVolume.toFloat() / maxVolume +
                    if (boostControlledByGesture) (initialBoost - VolumeBoostSpec.Default) else 0f
                var wasVolumeBoosted = boostControlledByGesture && initialBoost > VolumeBoostSpec.Default + VolumeBoostSpec.ActiveEpsilon
                val rawStartBrightness = window?.attributes?.screenBrightness?.takeIf { it >= 0f }
                    ?: (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, GestureTuning.DefaultSystemBrightness) / GestureTuning.SystemBrightnessMaximum)
                val startBrightness = rawStartBrightness - latestNightDim
                var direction: String? = null
                var targetPosition = startPosition
                var seekCancelled = false
                var released = false
                var cancelled = false
                var upTime = down.uptimeMillis
                var longPressLocked = false
                var speedBeforeHold: Float? = null
                var activeHoldSpeed = latestHoldSpeedValue.takeIf { it in Playback.HoldSpeedOptions } ?: Playback.HoldSpeed
                var holdConfirmed = false
                var holdLockArmed = false
                var holdAnchor = start
                var pinchStartSpan: Float? = null
                var pinchTriggered = false
                var boundaryHitEdge = 0 // -1 = min, +1 = max, 0 = inside
                val longPressDeadline = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
                latestActive(true)
                try {
                    while (true) {
                        if (!windowFocus.hasFocus || !hostView.hasWindowFocus()) { cancelled = true; break }
                        val event = if (direction == null && !longPressLocked && pinchStartSpan == null) {
                            val remaining = longPressDeadline - SystemClock.uptimeMillis()
                            if (remaining <= 0L) null else withTimeoutOrNull(remaining) { awaitPointerEvent() }
                        } else awaitPointerEvent()
                        if (!windowFocus.hasFocus || !hostView.hasWindowFocus()) { cancelled = true; break }
                        if (event == null) {
                            longPressLocked = true
                            previousTaps.clear()
                            if (controller.isPlaying) {
                                val targetHold = latestHoldSpeedValue.takeIf { it in Playback.HoldSpeedOptions } ?: Playback.HoldSpeed
                                activeHoldSpeed = targetHold
                                holdAnchor = start
                                holdLockArmed = false
                                val label = formatSpeedLabel(targetHold)
                                speedBeforeHold = controller.speed
                                controller.setSpeed(targetHold)
                                holdConfirmed = controller.speed == targetHold
                                latestHoldSpeed(holdConfirmed)
                                if (holdConfirmed) haptics.hold()
                                latestFeedback(
                                    GestureFeedback(
                                        text = if (holdConfirmed) "${label}× 倍速" else "当前片源暂不支持 ${label}×",
                                        kind = if (holdConfirmed) GestureFeedbackKind.HOLD_SPEED else GestureFeedbackKind.TEXT,
                                    ),
                                )
                            }
                            continue
                        }
                        val pressedChanges = event.changes.filter { it.pressed }
                        val pinchHandler = latestPinchZoom
                        if (pressedChanges.size >= 2 && !longPressLocked && direction == null && pinchHandler != null) {
                            previousTaps.clear()
                            val span = (pressedChanges[0].position - pressedChanges[1].position).getDistance()
                            if (pinchStartSpan == null) {
                                pinchStartSpan = span
                            } else if (!pinchTriggered) {
                                val diff = span - pinchStartSpan
                                if (abs(diff) >= pinchThresholdPx) {
                                    pinchTriggered = true
                                    haptics.detent()
                                    pinchHandler(diff > 0f)
                                }
                            }
                            event.changes.forEach { it.consume() }
                            continue
                        }
                        if (pinchStartSpan != null) {
                            if (pressedChanges.isEmpty()) { cancelled = true; break }
                            continue
                        }

                        val change = event.changes.firstOrNull { it.id == down.id }
                        val anotherPointer = event.changes.any { it.id != down.id && (it.pressed || it.previousPressed) }
                        if (change == null || change.isConsumed || anotherPointer) { cancelled = true; break }
                        if (!change.pressed) {
                            if (!longPressLocked && direction == null && (change.position - start).getDistance() > viewConfiguration.touchSlop) {
                                cancelled = true
                                previousTaps.clear()
                                break
                            }
                            if (longPressLocked) change.consume()
                            released = true
                            upTime = change.uptimeMillis
                            break
                        }
                        if (longPressLocked) {
                            change.consume()
                            if (change.position.x < 0f || change.position.y < 0f || change.position.x > size.width || change.position.y > size.height) {
                                cancelled = true
                                break
                            }
                            if (holdConfirmed) {
                                val holdDxDp = with(density) { (change.position.x - holdAnchor.x).toDp().value }
                                val holdDyDp = with(density) { (change.position.y - holdAnchor.y).toDp().value }
                                val baseHold = latestHoldSpeedValue.takeIf { it in Playback.HoldSpeedOptions } ?: Playback.HoldSpeed
                                val nextSpeed = resolveHoldSpeedFromDrag(baseHold, holdDxDp)
                                val nextArmed = latestLockHoldSpeed != null && holdDyDp <= -GestureTuning.HoldLockDragUpDp
                                if (abs(nextSpeed - activeHoldSpeed) > 0.05f) {
                                    controller.setSpeed(nextSpeed)
                                    if (abs(controller.speed - nextSpeed) < 0.05f) {
                                        activeHoldSpeed = nextSpeed
                                        haptics.detent()
                                    }
                                }
                                if (nextArmed != holdLockArmed) {
                                    holdLockArmed = nextArmed
                                    if (nextArmed) haptics.confirm() else haptics.detent()
                                }
                                val speedLabel = formatSpeedLabel(activeHoldSpeed)
                                latestFeedback(
                                    GestureFeedback(
                                        text = if (holdLockArmed) "松手锁定 ${speedLabel}×" else "${speedLabel}× 倍速",
                                        kind = GestureFeedbackKind.HOLD_SPEED,
                                        boosted = holdLockArmed,
                                    ),
                                )
                            }
                            continue
                        }
                        val delta: Offset = change.position - start
                        if (direction == null && delta.getDistance() > viewConfiguration.touchSlop) {
                            previousTaps.clear()
                            direction = if (abs(delta.x) >= abs(delta.y)) "seek" else if (start.x < size.width * GestureTuning.HalfWidth) "brightness" else "volume"
                        }
                        when (direction) {
                            "seek" -> {
                                if (duration > Playback.Start && size.width > 0) {
                                    if (!seekCancelled && delta.y < -cancelSeekDragPx) {
                                        seekCancelled = true
                                        haptics.detent()
                                    } else if (seekCancelled && delta.y > -cancelSeekDragPx * 0.6f) {
                                        seekCancelled = false
                                    }
                                    val windowMillis = minOf(duration, GestureTuning.SeekWindowMillis)
                                    targetPosition = (startPosition + (delta.x / size.width * windowMillis).toLong()).coerceIn(Playback.Start, duration)
                                    val offset = targetPosition - startPosition
                                    val fraction = (targetPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                                    val label = if (seekCancelled) "松手取消跳转"
                                    else "${if (offset >= Playback.Start) "+" else "−"}${formatTime(abs(offset))}  ·  ${formatTime(targetPosition)} / ${formatTime(duration)}"
                                    latestFeedback(GestureFeedback(label, GestureFeedbackKind.SEEK, progress = fraction, cancelled = seekCancelled))
                                } else latestFeedback(GestureFeedback("当前视频暂时无法定位"))
                            }
                            "brightness" -> {
                                val rawLevel = startBrightness - delta.y / size.height.coerceAtLeast(1)
                                val (level, dim) = if (latestNightDimChange != null) {
                                    resolveBrightnessAndNightDim(rawLevel)
                                } else {
                                    rawLevel.coerceIn(GestureTuning.MinimumBrightness, GestureTuning.FullRange) to 0f
                                }
                                val minAllowed = if (latestNightDimChange != null) {
                                    GestureTuning.MinimumBrightness - GestureTuning.MaxNightDimAlpha
                                } else GestureTuning.MinimumBrightness
                                val edge = when {
                                    rawLevel <= minAllowed -> -1
                                    rawLevel >= GestureTuning.FullRange -> 1
                                    else -> 0
                                }
                                if (edge != 0 && edge != boundaryHitEdge) haptics.boundary()
                                boundaryHitEdge = edge
                                window?.let { target -> target.attributes = target.attributes.apply { screenBrightness = level } }
                                latestNightDimChange?.invoke(dim)
                                if (dim > 0.01f) {
                                    val dimPct = (dim / GestureTuning.MaxNightDimAlpha * GestureTuning.Percent).roundToInt().coerceIn(1, 100)
                                    latestFeedback(
                                        GestureFeedback(
                                            text = "暗夜 $dimPct%",
                                            kind = GestureFeedbackKind.BRIGHTNESS,
                                            progress = (1f - dim / GestureTuning.MaxNightDimAlpha).coerceIn(0f, 1f),
                                        ),
                                    )
                                } else {
                                    latestFeedback(
                                        GestureFeedback(
                                            text = "${(level * GestureTuning.Percent).roundToInt()}%",
                                            kind = GestureFeedbackKind.BRIGHTNESS,
                                            progress = level,
                                        ),
                                    )
                                }
                            }
                            "volume" -> {
                                val rawLevel = startVolume - delta.y / size.height.coerceAtLeast(1)
                                val resolved = resolveVolumeAndBoost(rawLevel, maxVolume, allowBoost = true)
                                if (resolved.boosted != wasVolumeBoosted) {
                                    wasVolumeBoosted = resolved.boosted
                                    haptics.detent()
                                }
                                if (resolved.edge != 0 && resolved.edge != boundaryHitEdge) haptics.boundary()
                                boundaryHitEdge = resolved.edge
                                audio.setStreamVolume(AudioManager.STREAM_MUSIC, resolved.systemVolume, 0)
                                // 仅当系统音量本已满格或本次手势越过 100% 进入增强区时接管增益，避免戴耳机低于 100% 调音量时冲掉手动预设的对话增益。
                                if (boostControlledByGesture || resolved.boosted) {
                                    controller.setVolumeBoost(resolved.volumeBoost)
                                }
                                if (resolved.boosted && controller.isMuted) {
                                    controller.setMuted(false)
                                }
                                if (resolved.boosted) {
                                    val boostBar = ((resolved.volumeBoost - VolumeBoostSpec.Default) /
                                        (VolumeBoostSpec.Max - VolumeBoostSpec.Default)).coerceIn(0f, 1f)
                                    latestFeedback(
                                        GestureFeedback(
                                            text = "增强 ${formatVolumeBoostPercent(resolved.volumeBoost)}",
                                            kind = GestureFeedbackKind.VOLUME,
                                            progress = boostBar,
                                            boosted = true,
                                        ),
                                    )
                                } else {
                                    latestFeedback(
                                        GestureFeedback(
                                            text = "${(resolved.systemFraction * GestureTuning.Percent).roundToInt()}%",
                                            kind = GestureFeedbackKind.VOLUME,
                                            progress = resolved.systemFraction,
                                        ),
                                    )
                                }
                            }
                        }
                        if (direction != null) change.consume()
                    }
                    if (released && !cancelled && !longPressLocked) {
                        if (direction == null) {
                            val matched = previousTaps.lastOrNull {
                                down.uptimeMillis - it.upTime in doubleTapMinTime..doubleTapTimeout &&
                                    (start - it.position).getDistance() <= doubleTapSlop
                            }
                            previousTaps.filterNot { it === matched }.forEach(::queueTap)
                            if (matched != null) {
                                latestDoubleTap()
                            } else queueTap(PendingGestureTap(start, upTime))
                        } else if (direction == "seek" && duration > Playback.Start) {
                            if (!seekCancelled) latestSeek(targetPosition)
                        }
                    }
                } finally {
                    val lockedToKeepSpeed = released && !cancelled && longPressLocked && holdConfirmed && holdLockArmed && latestLockHoldSpeed != null
                    try {
                        if (lockedToKeepSpeed) {
                            latestLockHoldSpeed?.invoke(activeHoldSpeed)
                        } else {
                            speedBeforeHold?.let(controller::setSpeed)
                        }
                    } finally {
                        latestHoldSpeed(false)
                        if (holdConfirmed && !lockedToKeepSpeed) haptics.detent()
                        if (lockedToKeepSpeed) {
                            latestFeedback(GestureFeedback("已锁定 ${formatSpeedLabel(activeHoldSpeed)}×", kind = GestureFeedbackKind.HOLD_SPEED, boosted = true))
                        } else if (longPressLocked || cancelled || seekCancelled || !windowFocus.hasFocus || !hostView.hasWindowFocus()) {
                            latestFeedback(null)
                        }
                        latestActive(false)
                    }
                }
            }
        } finally {
            suspendPendingTaps()
            windowFocus.clearCancellation(cancelForFocusLoss)
        }
    })
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.takeUnless { it === this }?.activity()
    else -> null
}
