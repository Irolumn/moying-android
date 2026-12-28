package com.moying.app

import android.view.Surface
import android.view.SurfaceHolder
import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/** 供播放器界面展示的可选音轨 / 内嵌字幕轨描述。 */
data class MediaTrackOption(
    val id: String,
    val label: String,
    val selected: Boolean,
    val groupIndex: Int,
    val trackIndex: Int,
)

/** 播放器当前真实解码的视频/音频流规格信息（由 Media3 实测 Format 提供，不依赖片名猜测）。 */
@Immutable
data class VideoStreamInfo(
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 0f,
    val videoCodec: String? = null,
    val hdrLabel: String? = null,
    val audioCodec: String? = null,
    val audioChannels: Int = 0,
    val decoderName: String? = null,
    val softwareDecoding: Boolean = false,
    val autoRecoveredToSoftware: Boolean = false,
) {
    val resolutionTag: String? get() = resolutionTagFor(width, height)
    val highFrameRateTag: String? get() = highFrameRateTagFor(frameRate)
    val isPremiumSignal: Boolean get() = hdrLabel != null || resolutionTag == "4K"

    /** 供顶部液态玻璃微胶囊展示的高密度规格短标（如「4K HDR10」「1080P 60fps」「1080P」）。 */
    val compactSpecBadge: String?
        get() = listOfNotNull(resolutionTag, hdrLabel, highFrameRateTag)
            .take(2)
            .joinToString(" ")
            .ifBlank { null }

    /** 供「更多设置」抽屉展示的结构化信号规格条目。 */
    val detailChips: List<String>
        get() = buildList {
            if (width > 0 && height > 0) {
                val tag = resolutionTag
                add(if (tag != null) "$tag (${width}×${height})" else "${width}×${height}")
            }
            hdrLabel?.let { add(it) }
            videoCodec?.let { if (it != hdrLabel) add(it) }
            formatFrameRateChip(frameRate)?.let { add(it) }
            val audioSummary = listOfNotNull(audioCodec, audioChannelLabel(audioChannels))
                .joinToString(" ")
                .ifBlank { null }
            audioSummary?.let { add(it) }
            if (!decoderName.isNullOrBlank()) {
                add(
                    when {
                        autoRecoveredToSoftware -> "软解 · 自动自愈"
                        softwareDecoding -> "软件解码"
                        else -> "硬件解码"
                    },
                )
            }
        }

    val hasDetails: Boolean get() = detailChips.isNotEmpty()
}

/**
 * 按长短边联合判定分辨率级别，避免 2.39:1 电影宽银幕（如 3840×1600 / 1920×800）被误判降级。
 */
internal fun resolutionTagFor(width: Int, height: Int): String? {
    if (width <= 0 || height <= 0) return null
    val longEdge = maxOf(width, height)
    val shortEdge = minOf(width, height)
    return when {
        longEdge >= 3600 || shortEdge >= 2000 -> "4K"
        longEdge >= 2400 || shortEdge >= 1350 -> "2K"
        longEdge >= 1800 || shortEdge >= 1000 -> "1080P"
        longEdge >= 1200 || shortEdge >= 680 -> "720P"
        else -> null
    }
}

/** 仅在高帧率（≥ 48fps）时在顶部微胶囊突出显示，常规 24/25/30fps 保持简洁克制。 */
internal fun highFrameRateTagFor(frameRate: Float): String? {
    if (!frameRate.isFinite() || frameRate < 47.5f || frameRate > 240f) return null
    return when {
        frameRate >= 110f -> "120fps"
        frameRate >= 85f -> "90fps"
        frameRate >= 57f -> "60fps"
        else -> "50fps"
    }
}

internal fun formatFrameRateChip(frameRate: Float): String? {
    if (!frameRate.isFinite() || frameRate < 1f || frameRate > 240f) return null
    val nearest = round(frameRate)
    return if (abs(frameRate - nearest) < 0.1f) {
        "${nearest.toInt()}fps"
    } else {
        "${String.format(Locale.US, "%.2f", frameRate).trimEnd('0').trimEnd('.')}fps"
    }
}

internal fun audioChannelLabel(channelCount: Int): String? = when (channelCount) {
    1 -> "单声道"
    2 -> "立体声"
    6 -> "5.1"
    8 -> "7.1"
    else -> if (channelCount > 0) "${channelCount}ch" else null
}

/**
 * 生成顶部微胶囊的规格短标与内核文案：
 * - 竖屏独立液态玻璃胶囊保留完整内核标识（如「4K HDR10」+「Media3 · 硬解」）；
 * - 全屏顶栏紧凑模式在已有真实规格短标时自动精简前缀（如「4K HDR10」+「硬解」），避免挤压片名。
 */
internal fun formatEngineCapsuleText(
    engineBadge: String,
    streamInfo: VideoStreamInfo?,
    multiStreamBuffering: Boolean,
    compact: Boolean,
): Pair<String?, String> {
    val spec = streamInfo?.compactSpecBadge
    val base = if (compact && spec != null) {
        engineBadge.removePrefix("Media3 · ").ifBlank { engineBadge }
    } else {
        engineBadge
    }
    val engineLabel = if (multiStreamBuffering) "$base · 多路" else base
    return spec to engineLabel
}

/**
 * UI 唯一的播放器入口。
 * 界面通过这个接口控制实际播放器，不接触解码 SDK。
 */
interface PlayerController {
    val isPlaying: Boolean
    /** 用户的播放意愿；临时丢失画布或缓冲不会被误当作显式暂停。 */
    val playbackRequested: Boolean get() = isPlaying || isBuffering
    /** 当前媒体是否自然播放结束（用于自动连播下一集和定时播完停止）。 */
    val isCompleted: Boolean get() = false
    val speed: Float
    /** 当前是否处于播放器内静音态（不改动系统媒体音量，热切内核时保留）。 */
    val isMuted: Boolean get() = false
    fun setMuted(muted: Boolean) { }
    /** 当前影院音量增强倍率（1.0 = 100% 关闭，最高 2.0 = 200%，热切内核与同剧连播时保留）。 */
    val volumeBoost: Float get() = VolumeBoostSpec.Default
    fun setVolumeBoost(boost: Float) { }
    val isBuffering: Boolean get() = false
    val waitingForConnection: Boolean get() = false
    val reconnectAttempt: Int get() = 0
    /** 当前媒体是否已在画布上渲染出有效视频帧；首帧出现前可用海报平滑承接，避免黑屏闪断。 */
    val hasRenderedVideoFrame: Boolean get() = isPlaying && !isBuffering
    /** 画布新帧渲染或 Seek 完成递增序号，用于暂停态慢速跳转后精确触发视频折射补采。 */
    val frameCommitVersion: Long get() = 0L
    /** 主界面 SurfaceView 是否已接管播放画布（用于小窗回主屏时无黑闪无缝交接）。 */
    val mainSurfaceAttached: Boolean get() = false
    /** 当前生效的播放内核。 */
    val engine: PlaybackEngine get() = PlaybackEngine.SYSTEM
    /** 供播放器控制栏展示的精炼内核徽标（例如 "Media3 · 硬解" / "系统内核"）。 */
    val engineBadge: String get() = if (engine == PlaybackEngine.MEDIA3) "Media3" else "系统内核"
    /** 当前片源实测解码流规格信息（Media3 内核提供真实分辨率、HDR、帧率与编解码器）。 */
    val streamInfo: VideoStreamInfo? get() = null
    /** 热切换播放内核并无缝保留当前集、进度、倍速与画布；persist=true 时同时写入全局偏好。 */
    fun switchEngine(target: PlaybackEngine, persist: Boolean = false) { }
    /** 当前片源检测到的可选音轨列表（Media3 内核支持切换）。 */
    val audioTracks: List<MediaTrackOption> get() = emptyList()
    /** 当前片源检测到的内嵌字幕轨列表（Media3 内核支持切换）。 */
    val embeddedSubtitleTracks: List<MediaTrackOption> get() = emptyList()
    /** 当前时刻激活的内嵌字幕文本（由 Media3 onCues 推送）。 */
    val activeEmbeddedCueText: String? get() = null
    fun selectAudioTrack(option: MediaTrackOption) { }
    fun selectEmbeddedSubtitleTrack(option: MediaTrackOption?) { }
    val errorMessage: String? get() = null
    val videoAspectRatio: Float? get() = null
    /** 系统网络缓冲回调换算出的媒体位置（毫秒），不是磁盘缓存大小。 */
    val bufferedPosition: Long get() = 0L
    /** 在线播放代理实测缓冲速率（字节/秒），用于缓冲态直观提示当前吞吐。 */
    val bufferingBytesPerSecond: Long get() = 0L
    /** 当前是否已激活多路并行缓冲（Wi-Fi 且开关开启）。 */
    val multiStreamBuffering: Boolean get() = false
    val nextPreloadReady: Boolean get() = false
    /** 下一集实际连续缓存/平台报告的可播放时间；未知时为 0，不按下载字节猜测秒数。 */
    val nextBufferedDuration: Long get() = 0L
    val nextBufferedBytes: Long get() = 0L
    val nextPreloadDuration: Long get() = 0L
    /** 下一集尚无可展示字节/时长时的真实等待或重试状态。 */
    val nextPreloadMessage: String? get() = null

    /** 真实播放用：绑定画布（Mock 实现忽略） */
    fun attachSurface(holder: SurfaceHolder) { }
    fun detachSurface(holder: SurfaceHolder? = null) { }
    /** 悬浮小窗 TextureView 画布绑定：支持与主屏 SurfaceView 无感切换。 */
    fun attachOutputSurface(surface: Surface) { }
    fun detachOutputSurface(surface: Surface? = null) { }
    /** 输入：是否同时回收当前解码器；输出：保留地址、进度和可复用磁盘缓存。 */
    fun trimRetainedResources(releaseCurrent: Boolean) { }
    fun release() { }

    /** 真实播放用：指定这一集的地址、续播位置与内容身份键（原始地址不参与缓存键）。 */
    fun setDataSource(url: String, startMillis: Long, contentKey: String) = setDataSource(url, startMillis)

    /** 已声明的回源播放请求头由播放器代理处理。 */
    fun setDataSource(url: String, startMillis: Long, contentKey: String, headers: Map<String, String>) =
        setDataSource(url, startMillis, contentKey)

    /** 旧实现的兼容钩子；真实播放器同时重写此入口并转发到带键的重载，保留旧调用者。 */
    fun setDataSource(url: String, startMillis: Long) { }

    /** 输入：下一集 URL 与内容身份键；输出：后台预准备，空地址取消已有预加载。 */
    fun preload(url: String, contentKey: String) = preload(url)

    fun preload(url: String, contentKey: String, headers: Map<String, String>) = preload(url, contentKey)

    /** 旧实现的兼容钩子；真实播放器也保留单参数调用，内部重估预取则始终携带原内容键。 */
    fun preload(url: String) { }

    /** 输入：单集时长及续播位置（毫秒）；输出：无，准备新的媒体状态。 */
    fun prepare(durationMillis: Long, startMillis: Long = Playback.Start)

    fun play()

    fun pause()

    fun seek(positionMillis: Long)

    fun setSpeed(speed: Float)

    /** 输入：无；输出：最近确认的毫秒进度；准备/错误/重连不能用临时 0 覆盖有效进度。 */
    fun getPosition(): Long

    /** 输入：无；输出：最近有效总时长，暂时未知时保留已确认值。 */
    fun getDuration(): Long
}
