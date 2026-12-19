package com.moying.app

import java.util.Locale
import kotlin.math.abs

/** 空白段不请求逐帧回调。提前一帧唤醒，定位和倍速变化由播放状态主动中断等待。 */
internal fun danmakuIdleMillis(items: List<DanmakuItem>, now: Long, lifetime: Long, speed: Float): Long {
    var low = 0
    var high = items.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (items[mid].timeMillis <= now) low = mid + 1 else high = mid
    }
    if (low > 0 && now - items[low - 1].timeMillis <= maxOf(4_000L, lifetime)) return 0L
    val next = items.getOrNull(low) ?: return Long.MAX_VALUE
    val rate = speed.takeIf { it.isFinite() && it > 0f } ?: 1f
    return ((next.timeMillis - now) / rate).toLong().minus(16L).coerceAtLeast(0L)
}

/** 只在绘制时避开暂停按钮。占用的轨道不释放，恢复播放时仍按原轨迹前进。 */
internal data class DanmakuMask(val firstRow: Int, val endRow: Int, val left: Float, val right: Float) {
    fun overlaps(row: Int, x: Float, width: Float) =
        row >= firstRow && row < endRow && x < right && x + width > left
}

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
    private var totalRows = 0
    private var visibleStart = 0
    private var visibleEnd = 0
    private var nextIndex = 0
    private var processedMs = -1L

    fun forEachVisible(
        nowMs: Long,
        widthPx: Float,
        laneCount: Int,
        viewportRows: Int = laneCount,
        firstVisibleRow: Int = 0,
        lastVisibleRowExclusive: Int = viewportRows,
        mask: DanmakuMask? = null,
        draw: (item: DanmakuItem, lane: Int, x: Float) -> Unit,
    ) {
        if (widthPx <= 0f || laneCount <= 0 || viewportRows <= 0 || maxVisible <= 0) return
        visibleStart = firstVisibleRow.coerceIn(0, viewportRows)
        visibleEnd = lastVisibleRowExclusive.coerceIn(0, viewportRows)
        if (width != widthPx || totalRows != viewportRows || occupied.size != laneCount || abs(nowMs - processedMs) > windowMs) {
            totalRows = viewportRows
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
            val row = physicalRow(item, placement.lane)
            if (row < visibleStart || row >= visibleEnd) continue
            val x = if (item.mode == DanmakuMode.SCROLL) {
                val progress = (nowMs - item.timeMillis).toFloat() / scrollDurationMs
                width - (width + placement.width) * progress
            } else {
                ((width - placement.width) * 0.5f).coerceAtLeast(8f)
            }
            if (mask == null || !mask.overlaps(row, x, placement.width)) draw(item, placement.lane, x)
        }
    }

    private fun physicalRow(item: DanmakuItem, lane: Int) =
        if (item.mode == DanmakuMode.BOTTOM) totalRows - 1 - lane else lane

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
            // 三种模式共用物理行。底部弹幕从下往上编号，不能与顶部和滚动弹幕交叉。
            val row = physicalRow(previous.item, previous.lane)
            val lane = physicalRow(item, row)
            if (lane !in occupied.indices || occupied[lane]) continue
            if (scrolling && previous.item.mode == DanmakuMode.SCROLL) {
                // The gap varies linearly. Check it at entry, then when the leader exits.
                // Dense bursts can fail the first check without measuring any new text.
                val deltaMs = item.timeMillis - previous.item.timeMillis
                if (hasGap(deltaMs, previous.width)) {
                    if (textWidth < 0f) textWidth = measureWidth(item)
                    if (hasGap(deltaMs, textWidth)) continue
                }
            }
            occupied[lane] = true
        }
        val preferred = if (scrolling) ((item.timeMillis / 137L) % occupied.size).toInt() else 0
        for (offset in occupied.indices) {
            val lane = (preferred + offset) % occupied.size
            val row = physicalRow(item, lane)
            if (row >= visibleStart && row < visibleEnd && !occupied[lane]) {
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
