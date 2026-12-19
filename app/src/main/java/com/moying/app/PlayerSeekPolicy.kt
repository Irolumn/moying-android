package com.moying.app

internal object PlayerSeekPolicy {
    val seconds = listOf(5, 10, 15, 30)
    fun durationLabel(millis: Long): String = when {
        millis < 100L -> "<0.1s"
        millis % 1000L == 0L -> "${millis / 1000}s"
        else -> "${millis / 1000}.${(millis % 1000) / 100}s"
    }

    fun normalize(value: Int) = value.takeIf { it in seconds } ?: (Playback.DoubleTapSeekMillis / 1000).toInt()

    /** 仅在播放器已给出可用时长时定位，返回实际移动量以免片头片尾误报。 */
    fun move(position: Long, duration: Long, delta: Long): Long {
        if (duration <= 0L) return 0L
        val start = position.coerceIn(0L, duration)
        return delta.coerceIn(-start, duration - start)
    }
}
