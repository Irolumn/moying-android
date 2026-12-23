package com.moying.app

/**
 * 统一海报角标去噪与观看历史完播展示策略，避免满屏冗余占位角标与进度条语义冲突。
 */
internal object PosterBadgePolicy {
    private val highValueSignals = Regex(
        """(4k|2160p|hdr|dolby|杜比|imax|高码|蓝光原盘|更新|更至|连载|完结|全\s*\d+|第\s*\d+|\d+\s*[集期话])""",
        RegexOption.IGNORE_CASE,
    )
    private val boilerplateTokens = Regex(
        """(可直接播放|直接播放|免费观看|免费|中英双字|双语字幕|中文字幕|抢先版|抢先|完整版|高清|超清|标清|正片|中字|无字|双字|双语|国语|粤语|英语|日语|韩语|普通话|蓝光|1080p|720p|480p|hd|sd|bd|tc|ts|cam|hc|mp4|hls|版|[\s·•/\-_|【】\[\]()（）]+)""",
        RegexOption.IGNORE_CASE,
    )

    /** 过滤无区分度的通用占位与常规清晰度/字幕噪声（如「可直接播放」「HD中字」「BD1080P」），保留集数、完结与 4K/HDR/IMAX 等高价值信息。 */
    fun displayPosterStatus(rawStatus: String): String {
        val cleaned = rawStatus.trim()
        if (cleaned.isEmpty()) return ""
        if (highValueSignals.containsMatchIn(cleaned)) return cleaned
        val residual = boilerplateTokens.replace(cleaned, "").trim()
        if (residual.isEmpty()) return ""
        return cleaned
    }

    /** 仅展示有效数值评分（如 8.5），过滤 0.0 / 0 / 空串。 */
    fun displayPosterScore(rawScore: String): String {
        val cleaned = rawScore.trim()
        if (cleaned.isEmpty()) return ""
        val numeric = cleaned.toDoubleOrNull()
        if (numeric != null && numeric <= 0.0) return ""
        return cleaned
    }
}

/** 历史卡片的统一完播与进度展示快照，确保徽章文案与进度条比例始终自洽。 */
internal data class HistoryDisplayState(
    val episodeFinished: Boolean,
    val seriesFinished: Boolean,
    val badgeText: String?,
    val visualProgress: Float,
)

internal fun resolveHistoryDisplayState(
    record: WatchHistory,
    totalEpisodes: Int,
): HistoryDisplayState {
    val epFinished = isHistoryWatched(record)
    val safeTotal = totalEpisodes.coerceAtLeast(1)
    val seriesFinished = epFinished && record.displayEpisode >= safeTotal
    val rawProgress = if (record.durationMillis > 0L) {
        (record.positionMillis.toFloat() / record.durationMillis.toFloat()).coerceIn(0f, 1f)
    } else 0f
    // 已看完当前集时进度条视觉吸附 100%，消除“标着已看完但进度条还差一截”的语义矛盾。
    val visualProgress = if (epFinished) 1f else rawProgress
    val badgeText = when {
        seriesFinished -> "已看完"
        epFinished && safeTotal > 1 -> "本集已看完"
        else -> null
    }
    return HistoryDisplayState(
        episodeFinished = epFinished,
        seriesFinished = seriesFinished,
        badgeText = badgeText,
        visualProgress = visualProgress,
    )
}
