/*
 * Copyright 2025 Kyant
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 * Full license: assets/licenses/Kyant-Backdrop-Apache-2.0.txt.
 *
 * Adapted 2026-12-11 for Moying from Kyant0/AndroidLiquidGlass (kmp):
 * - app/src/commonMain/kotlin/com/kyant/backdrop/catalog/components/LiquidToggle.kt
 * - app/src/commonMain/kotlin/com/kyant/backdrop/catalog/utils/DampedDragAnimation.kt
 * Supports both direct damped horizontal dragging and tap-to-toggle morphing,
 * integrating Moying's theme slider-skin emblems, haptics, and reduced-motion rules.
 */
package com.moying.app

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

/** 计算水平拖拽后的开关进度（0f..1f），支持 LTR 与 RTL。 */
internal fun toggleDragFraction(
    currentFraction: Float,
    dragDeltaPx: Float,
    dragWidthPx: Float,
    isLtr: Boolean,
): Float {
    if (dragWidthPx <= 0f || !dragDeltaPx.isFinite()) return currentFraction.coerceIn(0f, 1f)
    val delta = dragDeltaPx / dragWidthPx
    val next = if (isLtr) currentFraction + delta else currentFraction - delta
    return next.coerceIn(0f, 1f)
}

/** 拖拽松手后按中点判定最终开关状态。 */
internal fun toggleCommitChecked(fraction: Float): Boolean = fraction >= 0.5f

/** Kyant0 LiquidToggle 速度果冻横向拉丝系数（边界有界）。 */
internal fun toggleThumbVelocityScaleX(baseScaleX: Float, velocity: Float): Float {
    val factor = 1f - ((velocity / 50f) * 0.75f).coerceIn(-0.20f, 0.20f)
    return (baseScaleX / factor).coerceIn(0.82f, 1.75f)
}

/** Kyant0 LiquidToggle 速度果冻纵向微收系数（边界有界）。 */
internal fun toggleThumbVelocityScaleY(baseScaleY: Float, velocity: Float): Float {
    val factor = 1f - ((velocity / 50f) * 0.25f).coerceIn(-0.20f, 0.20f)
    return (baseScaleY * factor).coerceIn(0.78f, 1.65f)
}

/** 复刻 Kyant0 DampedDragAnimation：驱动液态玻璃开关的阻尼跟手滑动、速度拉伸与按压玻璃化形变。 */
@Stable
internal class LiquidToggleMotionState(
    private val scope: CoroutineScope,
    initialFraction: Float,
    private val pressedScale: Float,
) {
    private val valueSpec = spring<Float>(dampingRatio = 1f, stiffness = 1000f, visibilityThreshold = 0.001f)
    private val velocitySpec = spring<Float>(dampingRatio = 0.5f, stiffness = 300f, visibilityThreshold = 0.01f)
    private val pressSpec = spring<Float>(dampingRatio = 1f, stiffness = 1000f, visibilityThreshold = 0.001f)
    private val scaleXSpec = spring<Float>(dampingRatio = 0.6f, stiffness = 250f, visibilityThreshold = 0.001f)
    private val scaleYSpec = spring<Float>(dampingRatio = 0.7f, stiffness = 250f, visibilityThreshold = 0.001f)

    private val valueAnim = Animatable(initialFraction.coerceIn(0f, 1f), 0.001f)
    private val velocityAnim = Animatable(0f, 0.01f)
    private val pressAnim = Animatable(0f, 0.001f)
    private val scaleXAnim = Animatable(1f, 0.001f)
    private val scaleYAnim = Animatable(1f, 0.001f)
    private val mutatorMutex = MutatorMutex()
    private val velocityTracker = VelocityTracker()

    val value: Float get() = valueAnim.value
    val targetValue: Float get() = valueAnim.targetValue
    val pressProgress: Float get() = pressAnim.value
    val scaleX: Float get() = scaleXAnim.value
    val scaleY: Float get() = scaleYAnim.value
    val velocity: Float get() = velocityAnim.value

    fun press(reducedMotion: Boolean) {
        velocityTracker.resetTracking()
        scope.launch {
            if (reducedMotion) {
                pressAnim.snapTo(0f)
                scaleXAnim.snapTo(1f)
                scaleYAnim.snapTo(1f)
            } else {
                launch { pressAnim.animateTo(1f, pressSpec) }
                launch { scaleXAnim.animateTo(pressedScale, scaleXSpec) }
                launch { scaleYAnim.animateTo(pressedScale, scaleYSpec) }
            }
        }
    }

    fun release(reducedMotion: Boolean) {
        scope.launch {
            if (reducedMotion) {
                pressAnim.snapTo(0f)
                scaleXAnim.snapTo(1f)
                scaleYAnim.snapTo(1f)
                velocityAnim.snapTo(0f)
                return@launch
            }
            withFrameNanos { }
            if (abs(valueAnim.value - valueAnim.targetValue) >= 0.025f) {
                snapshotFlow { valueAnim.value }
                    .filter { abs(it - valueAnim.targetValue) < 0.025f }
                    .first()
            }
            launch { pressAnim.animateTo(0f, pressSpec) }
            launch { scaleXAnim.animateTo(1f, scaleXSpec) }
            launch { scaleYAnim.animateTo(1f, scaleYSpec) }
            launch { velocityAnim.animateTo(0f, velocitySpec) }
        }
    }

    fun updateFraction(target: Float, reducedMotion: Boolean) {
        val clamped = target.coerceIn(0f, 1f)
        scope.launch {
            if (reducedMotion) {
                valueAnim.snapTo(clamped)
            } else {
                valueAnim.animateTo(clamped, valueSpec) {
                    recordVelocitySample(value)
                }
            }
        }
    }

    fun animateToChecked(checked: Boolean, reducedMotion: Boolean) {
        val target = if (checked) 1f else 0f
        scope.launch {
            mutatorMutex.mutate {
                if (reducedMotion) {
                    valueAnim.snapTo(target)
                    pressAnim.snapTo(0f)
                    scaleXAnim.snapTo(1f)
                    scaleYAnim.snapTo(1f)
                    velocityAnim.snapTo(0f)
                } else {
                    press(reducedMotion = false)
                    launch { valueAnim.animateTo(target, valueSpec) }
                    if (velocityAnim.value != 0f) {
                        launch { velocityAnim.animateTo(0f, velocitySpec) }
                    }
                    release(reducedMotion = false)
                }
            }
        }
    }

    private fun recordVelocitySample(currentValue: Float) {
        velocityTracker.addPosition(SystemClock.uptimeMillis(), Offset(currentValue, 0f))
        val targetVelocity = velocityTracker.calculateVelocity().x.coerceIn(-18f, 18f)
        scope.launch { velocityAnim.animateTo(targetVelocity, velocitySpec) }
    }
}

/**
 * 复刻 Kyant0/AndroidLiquidGlass Catalog 的 LiquidToggle：
 * - 静止态为润白液态胶囊，带柔和中空悬浮影；
 * - 按压或水平拖动时膨胀为透明棱镜液滴，实时折射底层背景与轨道色彩，呈现动态内阴影与定向高光；
 * - 点击整行或直接拖拽均可丝滑切换，并保留主题自定义滑块徽标。
 */
@Composable
internal fun LiquidToggle(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val feedback = LocalInteractionHaptics.current
    val reducedMotion = LocalReducedMotion.current
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val scope = rememberCoroutineScope()

    val trackWidthDp = 58.dp
    val trackHeightDp = 28.dp
    val thumbWidthDp = 36.dp
    val thumbHeightDp = 24.dp
    val insetDp = 2.dp
    val dragTravelDp = trackWidthDp - thumbWidthDp - insetDp * 2
    val dragTravelPx = with(density) { dragTravelDp.toPx() }
    val insetPx = with(density) { insetDp.toPx() }
    val trackWidthPx = with(density) { trackWidthDp.toPx() }
    val trackHeightPx = with(density) { trackHeightDp.toPx() }

    val latestChecked by rememberUpdatedState(checked)
    val latestOnCheckedChange by rememberUpdatedState(onCheckedChange)
    val latestEnabled by rememberUpdatedState(enabled)
    val latestReduced by rememberUpdatedState(reducedMotion)

    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(if (checked) 1f else 0f) }
    val motion = remember(scope) {
        LiquidToggleMotionState(
            scope = scope,
            initialFraction = if (checked) 1f else 0f,
            pressedScale = 1.38f,
        )
    }

    LaunchedEffect(checked, dragging, reducedMotion) {
        if (!dragging) {
            val target = if (checked) 1f else 0f
            dragFraction = target
            if (abs(motion.targetValue - target) > 0.001f || abs(motion.value - target) > 0.001f) {
                motion.animateToChecked(checked, reducedMotion)
            }
        }
    }

    val offTrackColor = if (Theme.isDark) {
        Color(0xFF787880).copy(alpha = 0.36f)
    } else {
        Color(0xFF787880).copy(alpha = 0.22f)
    }
    val onTrackColor = if (!enabled) Theme.Colors.Elevated.copy(alpha = 0.5f) else Theme.Colors.Accent
    val pillShape = RoundedCornerShape(Theme.Radius.Pill)
    val isDark = Theme.isDark
    val lightDir = LocalGlassLight.current
    val switchSkin = Theme.effectiveSliderSkin

    // 纵向热区扩至 44dp（视觉轨道仍保持精致的 58×28dp），显著降低点按误触率。
    Box(
        modifier = modifier
            .size(trackWidthDp, 44.dp)
            .pointerInput(enabled, isLtr, dragTravelPx) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val startFraction = if (latestChecked) 1f else 0f
                    dragFraction = startFraction
                    dragging = true
                    var moved = false
                    var cancelledByScroll = false
                    var lastHalf = toggleCommitChecked(startFraction)
                    motion.press(latestReduced)
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val totalDelta = change.position - down.position
                            if (!change.pressed) {
                                val withinSlop = abs(totalDelta.x) < viewConfiguration.touchSlop &&
                                    abs(totalDelta.y) < viewConfiguration.touchSlop
                                val validTap = !moved && !cancelledByScroll && !change.isConsumed && withinSlop
                                if (moved || validTap) {
                                    change.consume()
                                    val nextChecked = if (moved) toggleCommitChecked(dragFraction) else !latestChecked
                                    dragFraction = if (nextChecked) 1f else 0f
                                    dragging = false
                                    if (moved) {
                                        motion.updateFraction(dragFraction, latestReduced)
                                        motion.release(latestReduced)
                                    } else {
                                        motion.animateToChecked(nextChecked, latestReduced)
                                    }
                                    if (nextChecked != latestChecked && latestEnabled) {
                                        feedback.confirm()
                                        latestOnCheckedChange(nextChecked)
                                    }
                                }
                                break
                            }
                            val delta = change.position - change.previousPosition
                            if (!moved) {
                                // 若父级滚动容器已消费手势，或纵向位移先超触控阈值，则立即退出让位给垂直滚动，彻底杜绝滑屏误切开关。
                                if (change.isConsumed || (abs(totalDelta.y) > viewConfiguration.touchSlop * 0.8f && abs(totalDelta.y) > abs(totalDelta.x))) {
                                    cancelledByScroll = true
                                    break
                                }
                                if (abs(totalDelta.x) > viewConfiguration.touchSlop * 0.45f && abs(totalDelta.x) >= abs(totalDelta.y)) {
                                    moved = true
                                    feedback.tap()
                                }
                            }
                            if (moved) {
                                change.consume()
                                dragFraction = toggleDragFraction(dragFraction, delta.x, dragTravelPx, isLtr)
                                val currentHalf = toggleCommitChecked(dragFraction)
                                if (currentHalf != lastHalf) {
                                    lastHalf = currentHalf
                                    feedback.detent()
                                }
                                motion.updateFraction(dragFraction, latestReduced)
                            }
                        }
                    } finally {
                        if (dragging) {
                            dragging = false
                            val restore = if (latestChecked) 1f else 0f
                            dragFraction = restore
                            motion.updateFraction(restore, latestReduced)
                            motion.release(latestReduced)
                        }
                    }
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        // 轨道底槽（视觉维持 58×28dp，居中置于 44dp 热区盒内）
        Box(
            Modifier
                .size(trackWidthDp, trackHeightDp)
                .clip(pillShape)
                .drawBehind {
                    val f = motion.value.coerceIn(0f, 1f)
                    drawRect(lerp(offTrackColor, onTrackColor, f))
                },
        )

        // 液态玻璃滑钮：按压与拖拽时由白胶囊渐变为通透色散液滴，并折射轨道投影与壁纸
        AmbientGlassSurface(
            modifier = Modifier
                .size(thumbWidthDp, thumbHeightDp)
                .graphicsLayer {
                    val f = motion.value.coerceIn(0f, 1f)
                    translationX = if (isLtr) {
                        insetPx + dragTravelPx * f
                    } else {
                        -(insetPx + dragTravelPx * f)
                    }
                    scaleX = toggleThumbVelocityScaleX(motion.scaleX, motion.velocity)
                    scaleY = toggleThumbVelocityScaleY(motion.scaleY, motion.velocity)
                },
            shape = pillShape,
            tint = Color.Transparent,
            lightResponse = false,
            style = CatalogGlassStyle.SLIDER_THUMB,
            materialProgressProvider = { motion.pressProgress },
            shadow = {
                LiquidGlassShadow(
                    radius = 4.dp,
                    offset = DpOffset(0.dp, 1.5.dp),
                    color = Color.Black.copy(alpha = if (isDark) 0.28f else 0.11f),
                )
            },
            innerShadow = {
                val p = motion.pressProgress.coerceIn(0f, 1f)
                if (p > 0.01f) {
                    LiquidGlassInnerShadow(
                        radius = 4.dp * p,
                        offset = DpOffset(0.dp, 2.dp * p),
                        color = Color.Black.copy(alpha = 0.20f),
                        alpha = p,
                    )
                } else null
            },
            highlight = {
                val p = motion.pressProgress.coerceIn(0f, 1f)
                if (p > 0.01f) {
                    LiquidGlassHighlight(
                        width = 0.5.dp,
                        blurRadius = 0.25.dp,
                        alpha = p * 0.85f,
                        mode = LiquidGlassHighlightMode.AMBIENT,
                        falloff = 1.65f,
                        darkWeight = 0.65f,
                        lightDirection = lightDir.value,
                    )
                } else null
            },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val p = motion.pressProgress.coerceIn(0f, 1f)
                val f = motion.value.coerceIn(0f, 1f)
                val trackTint = lerp(offTrackColor, onTrackColor, f)
                // 复刻 Kyant0 trackBackdrop 投影：按压液滴化后显现被玻璃透镜微微放缩折射的轨道色彩。
                if (p > 0.01f) {
                    val projScaleX = (2f / 3f) + (0.78f - 2f / 3f) * p
                    val projScaleY = 0.78f * p
                    val thumbLeft = insetPx + dragTravelPx * (if (isLtr) f else 1f - f)
                    scale(projScaleX, projScaleY) {
                        drawRoundRect(
                            color = trackTint.copy(alpha = trackTint.alpha * p),
                            topLeft = Offset(-thumbLeft, -insetPx),
                            size = Size(trackWidthPx, trackHeightPx),
                            cornerRadius = CornerRadius(trackHeightPx * 0.5f, trackHeightPx * 0.5f),
                        )
                    }
                }
                // 静止纯白胶囊 -> 按压/拖拽透明液态玻璃滴。
                val fillAlpha = (1f - p).coerceIn(0f, 1f)
                if (fillAlpha > 0.005f) {
                    drawRect(Color.White.copy(alpha = fillAlpha))
                }
                if (switchSkin != SliderSkin.LIQUID_GLASS && fillAlpha > 0.25f) {
                    val emblemTint = if (f >= 0.5f) onTrackColor else Theme.Colors.Secondary.copy(alpha = 0.6f)
                    drawSwitchSkinEmblem(switchSkin, emblemTint.copy(alpha = emblemTint.alpha * fillAlpha))
                }
            }
        }
    }
}
