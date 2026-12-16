package com.moying.app

import java.util.Locale
import kotlin.math.abs

/** One layout per overlay. Items are sorted by start time, including ties in source order. */
internal class DanmakuLayout(
    private val items: List<DanmakuItem>,
    private val scrollDurationMs: Long,
    private val showTopBottom: Boolean,
    private val blockWords: List<String>,
    private val maxVisible: Int,
    private val measureWidth: (DanmakuItem) -> Float,
) {
    private class Placement(val item: DanmakuItem, val lane: Int, val width: Float, val endMs: Long)

    private val history = ArrayList<Placement>()
    private val windowMs = maxOf(scrollDurationMs, STATIC_DURATION_MS)
    private var width = 0f
    private var occupied = BooleanArray(0)
    private var nextIndex = 0
    private var processedMs = -1L

    fun forEachVisible(
        nowMs: Long,
        widthPx: Float,
        laneCount: Int,
        draw: (item: DanmakuItem, lane: Int, x: Float) -> Unit,
    ) {
        if (widthPx <= 0f || laneCount <= 0 || maxVisible <= 0) return
        if (width != widthPx || occupied.size != laneCount || abs(nowMs - processedMs) > windowMs) {
            width = widthPx
            occupied = BooleanArray(laneCount)
            history.clear()
            // Seek directly into a bounded window. Include one extra lifetime for clock corrections.
            val startMs = (nowMs - 2 * windowMs).coerceAtLeast(0L)
            var low = 0
            var high = items.size
            while (low < high) {
                val mid = (low + high) ushr 1
                if (items[mid].timeMillis < startMs) low = mid + 1 else high = mid
            }
            nextIndex = low
            processedMs = nowMs
        }
        // The player clock can move back slightly after interpolation. Replay the same assignments.
        processedMs = maxOf(processedMs, nowMs)
        if (nextIndex < items.size && items[nextIndex].timeMillis <= nowMs) {
            history.removeAll { it.endMs <= nowMs - windowMs }
            while (nextIndex < items.size && items[nextIndex].timeMillis <= nowMs) {
                admit(items[nextIndex++])
            }
        }
        for (index in history.indices) {
            val placement = history[index]
            val item = placement.item
            if (item.timeMillis > nowMs || nowMs >= placement.endMs) continue
            val x = if (item.mode == DanmakuMode.SCROLL) {
                val progress = (nowMs - item.timeMillis).toFloat() / scrollDurationMs
                width - (width + placement.width) * progress
            } else {
                ((width - placement.width) * 0.5f).coerceAtLeast(8f)
            }
            draw(item, placement.lane, x)
        }
    }

    private fun admit(item: DanmakuItem) {
        val scrolling = item.mode == DanmakuMode.SCROLL
        if (!scrolling && !showTopBottom) return
        if (blockWords.isNotEmpty()) {
            val text = item.text.lowercase(Locale.ROOT)
            if (blockWords.any { it in text }) return
        }
        occupied.fill(false)
        var active = 0
        var textWidth = -1f
        for (index in history.indices) {
            val previous = history[index]
            if (previous.endMs <= item.timeMillis) continue
            if (++active >= maxVisible) return
            if (previous.item.mode != item.mode || occupied[previous.lane]) continue
            if (scrolling) {
                // The gap varies linearly. Check it at entry, then when the leader exits.
                // Dense bursts can fail the first check without measuring any new text.
                val deltaMs = item.timeMillis - previous.item.timeMillis
                if (hasGap(deltaMs, previous.width)) {
                    if (textWidth < 0f) textWidth = measureWidth(item)
                    if (hasGap(deltaMs, textWidth)) continue
                }
            }
            occupied[previous.lane] = true
        }
        val preferred = if (scrolling) ((item.timeMillis / 137L) % occupied.size).toInt() else 0
        for (offset in occupied.indices) {
            val lane = (preferred + offset) % occupied.size
            if (!occupied[lane]) {
                val duration = if (scrolling) scrollDurationMs else STATIC_DURATION_MS
                if (textWidth < 0f) textWidth = measureWidth(item)
                history.add(Placement(item, lane, textWidth, item.timeMillis + duration))
                return
            }
        }
        // No safe lane at entry. Never insert a skipped comment in the middle of the screen.
    }

    private fun hasGap(deltaMs: Long, textWidth: Float): Boolean =
        deltaMs * (width + textWidth) >= scrollDurationMs * (textWidth + GAP_PX)

    private companion object {
        const val STATIC_DURATION_MS = 4_000L
        const val GAP_PX = 24f
    }
}
