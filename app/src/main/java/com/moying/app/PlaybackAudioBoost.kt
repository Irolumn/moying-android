package com.moying.app

import android.media.audiofx.LoudnessEnhancer
import kotlin.math.roundToInt

/** 影院音量增强参数：通过 Android 原生 LoudnessEnhancer（含软限幅）在 100%–200% 区间提供清晰人声增益。 */
internal object VolumeBoostSpec {
    const val Default = 1.0f
    const val Max = 2.0f
    const val ActiveEpsilon = 0.01f
    /** 200% 对应 +15 dB（1500 mB），兼顾嘈杂环境/低音轨清晰度与内置软限幅防破音。 */
    const val MaxGainMillibels = 1_500
    val Presets = listOf(1.0f, 1.35f, 1.7f, 2.0f)
}

internal fun clampVolumeBoost(boost: Float): Float =
    if (boost.isFinite()) boost.coerceIn(VolumeBoostSpec.Default, VolumeBoostSpec.Max) else VolumeBoostSpec.Default

internal fun volumeBoostToMillibels(boost: Float, muted: Boolean = false): Int {
    if (muted) return 0
    val clamped = clampVolumeBoost(boost)
    if (clamped <= VolumeBoostSpec.Default + VolumeBoostSpec.ActiveEpsilon) return 0
    return ((clamped - VolumeBoostSpec.Default) * VolumeBoostSpec.MaxGainMillibels)
        .roundToInt()
        .coerceIn(0, VolumeBoostSpec.MaxGainMillibels)
}

internal fun formatVolumeBoostPercent(boost: Float): String =
    "${(clampVolumeBoost(boost) * 100f).roundToInt()}%"

/** 仅在切换到不同影片时自动归零音量增强，同剧连播下一集保留；防止从低音量电影切到高音量番剧炸耳。 */
internal fun shouldResetVolumeBoostForMovieChange(previousMovieId: String?, nextMovieId: String): Boolean =
    !previousMovieId.isNullOrBlank() && previousMovieId != nextMovieId

internal data class ResolvedVolumeGesture(
    val systemVolume: Int,
    val systemFraction: Float,
    val volumeBoost: Float,
    val boosted: Boolean,
    val edge: Int,
)

internal data class VolumeGestureStep(
    val resolved: ResolvedVolumeGesture,
    val applyVolumeBoost: Boolean,
    val boostOwnedByGesture: Boolean,
)

/**
 * 跟踪单次右侧音量手势对「影院音量增强」的接管状态：
 * - 起手时系统音量已满格，或本次手势中首次越过 100% 进入增强区后，即记为本次手势已接管增强；
 * - 接管后在同一手势内回落到 100% 及以下时，会把默认增益 1.0f 写回控制器，彻底避免增强残留；
 * - 若整次手势始终在系统满格以下调节，则不接管增强，保留用户在「更多设置」中手动选定的影院预设。
 */
internal class VolumeGestureBoostTracker(
    initialSystemVolume: Int,
    maxVolume: Int,
    initialBoost: Float,
) {
    private val safeMax = maxVolume.coerceAtLeast(1)
    private val safeInitialVolume = initialSystemVolume.coerceIn(0, safeMax)
    private val clampedInitialBoost = clampVolumeBoost(initialBoost)

    var boostOwnedByGesture: Boolean = safeInitialVolume >= safeMax
        private set

    val startLevel: Float = safeInitialVolume.toFloat() / safeMax.toFloat() +
        if (boostOwnedByGesture) (clampedInitialBoost - VolumeBoostSpec.Default) else 0f

    val initiallyBoosted: Boolean = boostOwnedByGesture &&
        clampedInitialBoost > VolumeBoostSpec.Default + VolumeBoostSpec.ActiveEpsilon

    fun step(rawLevel: Float, allowBoost: Boolean = true): VolumeGestureStep {
        val resolved = resolveVolumeAndBoost(rawLevel, safeMax, allowBoost = allowBoost)
        if (resolved.boosted) {
            boostOwnedByGesture = true
        }
        return VolumeGestureStep(
            resolved = resolved,
            applyVolumeBoost = boostOwnedByGesture,
            boostOwnedByGesture = boostOwnedByGesture,
        )
    }
}

/**
 * 右侧音量连续上滑超过 100% 后无缝进入「影院音量增强（101%–200%）」，与左侧「暗夜柔光护眼」对称：
 * - rawLevel <= 1.0：调整系统媒体音量，自动退出音量增强；
 * - rawLevel > 1.0：锁定系统满音量并按超滑行程平滑增加 LoudnessEnhancer 增益。
 */
internal fun resolveVolumeAndBoost(
    rawLevel: Float,
    maxVolume: Int,
    allowBoost: Boolean = true,
): ResolvedVolumeGesture {
    val safeMax = maxVolume.coerceAtLeast(1)
    val safeRaw = if (rawLevel.isFinite()) rawLevel else 0f
    if (!allowBoost || safeRaw <= 1f) {
        val level = safeRaw.coerceIn(0f, 1f)
        val volume = (level * safeMax).roundToInt().coerceIn(0, safeMax)
        val fraction = volume.toFloat() / safeMax.toFloat()
        val edge = when {
            volume <= 0 -> -1
            !allowBoost && volume >= safeMax -> 1
            else -> 0
        }
        return ResolvedVolumeGesture(
            systemVolume = volume,
            systemFraction = fraction,
            volumeBoost = VolumeBoostSpec.Default,
            boosted = false,
            edge = edge,
        )
    }
    val clampedBoost = safeRaw.coerceIn(VolumeBoostSpec.Default, VolumeBoostSpec.Max)
    val active = clampedBoost > VolumeBoostSpec.Default + VolumeBoostSpec.ActiveEpsilon
    val edge = if (safeRaw >= VolumeBoostSpec.Max) 1 else 0
    return ResolvedVolumeGesture(
        systemVolume = safeMax,
        systemFraction = 1f,
        volumeBoost = if (active) clampedBoost else VolumeBoostSpec.Default,
        boosted = active,
        edge = edge,
    )
}

/**
 * 线程/异常安全的 LoudnessEnhancer 生命周期封装：
 * - 严禁绑定 sessionId <= 0（规避 Media3 1.5+ 初始化前 session 未就绪或全局混音触发 initCheck -3）；
 * - 仅在增益 > 0 时按需创建原生音效实例，归零/静音/闪避时立即停用释放，常态零 DSP 功耗；
 * - 所有原生 AudioEffect 调用均以 runCatching 兜底，兼容不支持该音效的碎片化机型。
 */
internal class PlaybackLoudnessBooster {
    private var attachedSessionId: Int = 0
    private var enhancer: LoudnessEnhancer? = null
    private var targetBoost: Float = VolumeBoostSpec.Default
    private var suppressed: Boolean = false

    fun attachSession(audioSessionId: Int) {
        if (audioSessionId <= 0) {
            detach()
            return
        }
        if (attachedSessionId != audioSessionId) {
            releaseEffectOnly()
            attachedSessionId = audioSessionId
        }
        syncEffect()
    }

    fun update(boost: Float, suppressed: Boolean) {
        targetBoost = clampVolumeBoost(boost)
        this.suppressed = suppressed
        syncEffect()
    }

    fun detach() {
        attachedSessionId = 0
        releaseEffectOnly()
    }

    fun reset() {
        targetBoost = VolumeBoostSpec.Default
        suppressed = false
        detach()
    }

    private fun syncEffect() {
        val gainMb = volumeBoostToMillibels(targetBoost, muted = suppressed)
        if (gainMb <= 0 || attachedSessionId <= 0) {
            releaseEffectOnly()
            return
        }
        val active = enhancer ?: runCatching { LoudnessEnhancer(attachedSessionId) }.getOrNull()?.also { enhancer = it }
            ?: return
        runCatching {
            active.setTargetGain(gainMb)
            if (!active.enabled) active.enabled = true
        }.onFailure {
            releaseEffectOnly()
        }
    }

    private fun releaseEffectOnly() {
        val old = enhancer ?: return
        enhancer = null
        runCatching { old.enabled = false }
        runCatching { old.release() }
    }
}
