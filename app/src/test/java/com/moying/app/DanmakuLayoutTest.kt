package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DanmakuLayoutTest {
    private fun comment(time: Long, text: String, mode: DanmakuMode = DanmakuMode.SCROLL) =
        DanmakuItem(time, mode, -1, text)

    private fun layout(vararg items: DanmakuItem, limit: Int = 36, fixed: Boolean = true) =
        DanmakuLayout(items.toList(), 8_500L, fixed, emptyList(), limit) { it.text.length * 100f }

    private data class Drawn(val text: String, val lane: Int, val x: Float)

    private fun DanmakuLayout.at(time: Long, lanes: Int = 2, width: Float = 1000f) = buildList {
        forEachVisible(time, width, lanes) { item, lane, x -> add(Drawn(item.text, lane, x)) }
    }

    @Test fun disappearingLeaderNeverMovesItsFollowerEvenAfterClockCorrection() {
        var measurements = 0
        val layout = DanmakuLayout(listOf(comment(0, "first"), comment(2_192, "second")),
            8_500L, true, emptyList(), 36) { measurements++; 700f }
        val before = layout.at(8_499).last()
        assertEquals(1, before.lane)
        val after = layout.at(8_501).single()
        assertEquals(before.lane, after.lane)
        assertTrue(after.x < before.x)
        assertEquals(before, layout.at(8_499).last())
        assertEquals(after, layout.at(8_501).single())
        assertEquals(2, measurements)
    }

    @Test fun longFollowerCannotCatchShortLeaderButSafePairsShareOneLane() {
        val layout = layout(comment(0, "a"), comment(2_192, "bbbbbbbbbb"), comment(3_000, "c"))
        val frame = layout.at(3_000)
        assertEquals(listOf(0, 1, 0), frame.map { it.lane })
        for (time in 3_000L until 8_500L step 17) {
            val rows = layout.at(time)
            assertEquals(frame.map { it.lane }, rows.map { it.lane })
            assertTrue(rows[2].x >= rows[0].x + 100f + 24f)
        }
    }

    @Test fun fixedRowsDoNotCompactAndOnlyNewArrivalsFillTheHole() {
        for (mode in listOf(DanmakuMode.TOP, DanmakuMode.BOTTOM)) {
            val layout = layout(comment(0, "a", mode), comment(500, "b", mode), comment(4_100, "c", mode))
            assertEquals(listOf(0, 1), layout.at(3_999).map { it.lane })
            assertEquals(1, layout.at(4_000).single().lane)
            assertEquals(listOf(1, 0), layout.at(4_100).map { it.lane })
        }
    }

    @Test fun skippedEntriesStayHiddenAndIdenticalCommentsKeepDistinctSlots() {
        val same = comment(0, "same")
        val layout = layout(same, same, comment(500, "skipped"), comment(8_500, "new"))
        assertEquals(listOf(0, 1), layout.at(500).map { it.lane })
        assertEquals("new", layout.at(8_500).single().text)
        val limited = layout(same, comment(1_000, "over limit", DanmakuMode.TOP), limit = 1)
        assertEquals("same", limited.at(1_000).single().text)
        assertTrue(layout(comment(1, "top", DanmakuMode.TOP), fixed = false).at(2).isEmpty())
    }

    @Test fun fullLanesRejectDenseBurstsWithoutMeasuringEveryComment() {
        var measured = 0
        val items = List(10_000) { comment(0, it.toString()) }
        val layout = DanmakuLayout(items, 8_500L, true, emptyList(), 36) { measured++; 100f }
        assertEquals(8, layout.at(100, lanes = 8).size)
        assertEquals(8, layout.at(8_499, lanes = 8).size)
        assertEquals(8, measured)
    }

    @Test fun seekingAcrossWindowsAndResizingDiscardInvalidPositions() {
        val layout = layout(comment(0, "a"), comment(2_192, "bbbbbbbbbb"), comment(50_000, "end"))
        val initial = layout.at(3_000)
        assertEquals("end", layout.at(50_100).single().text)
        assertEquals(initial, layout.at(3_000))
        assertEquals("a", layout.at(3_000, lanes = 1).single().text)
        assertEquals(listOf(0, 0), layout.at(3_000, lanes = 1, width = 4_000f).map { it.lane })
        assertTrue(layout.at(90_000).isEmpty())
    }
}
