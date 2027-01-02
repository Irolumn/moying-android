package com.moying.app

import kotlin.math.PI
import kotlin.math.sin

/** 起跳等动作会暂停调度协程，下一拍的选择需要活到动作落定。 */
internal class MomoRhythm {
    private var first = true
    private var followUp = false

    fun delayRange(level: MomoActivityLevel): LongRange = when {
        followUp -> 1_400L..2_800L
        first -> level.initialDelayRangeMs
        else -> level.idleCooldownRangeMs
    }

    /** 等待结束且确实可以行动时才消费，防止暂停时丢拍。 */
    fun beginBeat(): Boolean {
        first = false
        val continuing = followUp
        followUp = false
        return continuing
    }

    fun queueFollowUp() { followUp = true }
    fun interrupt() { followUp = false }
}

// 翻爬表 0 与探头首帧相同，15 与站姿首帧相同，10–14 基本静止。
internal val momoClimbFrames = (0..9).toList() + 15

/** 整段反应从直立开始、回到直立，轻晃在中段最明显。 */
internal fun momoReactionTilt(frame: Int, frameCount: Int): Float {
    if (frame <= 0 || frame >= frameCount - 1) return 0f
    val phase = PI * frame / (frameCount - 1)
    return (sin(phase) * sin(phase * 4) * 7.5).toFloat()
}

/**
 * 体积守恒微挤压/拉伸脉冲：始终以脚底接触点为基准，守住像素清晰度与零漂浮着地感。
 * 返回 `(scaleX, scaleY)`，限制在克制幅度内避免破坏像素比例。
 */
internal enum class MomoBounceImpulse(val targetScaleY: Float) {
    TAKEOFF(1.07f),
    LANDING(0.90f),
    PICKUP(1.08f),
    TURN_HOP(0.95f),
}

internal fun momoVolumePreservingScale(scaleY: Float): Pair<Float, Float> {
    val sy = scaleY.coerceIn(0.88f, 1.10f)
    val sx = (1f / sy).coerceIn(0.90f, 1.13f)
    return sx to sy
}

/**
 * 拎起拖拽惯性钟摆物理（阻尼谐振子）：
 * 手指横移时墨墨的裙摆与双腿自然滞后轻摆，手停住后在两拍内柔顺回正到垂直态。
 */
internal class MomoDragPendulum(
    private val stiffness: Float = 155f,
    private val damping: Float = 13.5f,
    private val maxAngleDeg: Float = 17f,
) {
    var angleDeg: Float = 0f
        private set
    private var angularVel: Float = 0f

    fun reset() {
        angleDeg = 0f
        angularVel = 0f
    }

    /** 注入一帧横向拖动位移脉冲（像素）：右拖产生负摆角（身体滞后向左倾），左拖相反。 */
    fun injectDragDx(dxPx: Float) {
        val impulse = (-dxPx * 4.2f).coerceIn(-210f, 210f)
        angularVel = (angularVel + impulse).coerceIn(-360f, 360f)
    }

    /** 推进阻尼钟摆积分（每帧调用，`dtSec` 限制在 0.001..0.05s 保证数值稳定）。 */
    fun step(dtSec: Float): Float {
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        val accel = -stiffness * angleDeg - damping * angularVel
        angularVel += accel * dt
        angleDeg = (angleDeg + angularVel * dt).coerceIn(-maxAngleDeg, maxAngleDeg)
        if (kotlin.math.abs(angleDeg) < 0.04f && kotlin.math.abs(angularVel) < 0.25f) {
            angleDeg = 0f
            angularVel = 0f
        }
        return angleDeg
    }
}
