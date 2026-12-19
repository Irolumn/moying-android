package com.moying.app

/** 仅调节视频玻璃取样，不改视频或手势的刷新率。延迟包含 PixelCopy 和主线程回调排队。 */
internal class VideoGlassCadence {
    private var slow = 0
    private var healthy = 0
    private var tier = 0
    val intervalMillis: Long get() = when (tier) { 0 -> 33L; 1 -> 50L; else -> 66L }

    fun observe(elapsedMillis: Long) {
        when {
            elapsedMillis >= intervalMillis - 5L -> {
                healthy = 0
                if (++slow >= 3) {
                    tier = (tier + 1).coerceAtMost(2)
                    slow = 0
                }
            }
            elapsedMillis <= 18L -> {
                slow = 0
                if (++healthy >= 20) {
                    tier = (tier - 1).coerceAtLeast(0)
                    healthy = 0
                }
            }
            else -> { slow = 0; healthy = 0 }
        }
    }

    fun reset() { slow = 0; healthy = 0; tier = 0 }
}

internal fun liveVideoGlass(
    playing: Boolean, buffering: Boolean, visibleConsumer: Boolean, ambient: Boolean, focused: Boolean,
) = playing && !buffering && focused && (visibleConsumer || ambient)
