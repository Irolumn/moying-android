package com.moying.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertEquals
import org.junit.Test

class HorizontalPageConnectionTest {
    @Test
    fun navigationOnlyPagerLeavesAllChildMovementAlone() {
        val movement = Offset(4f, 17f)
        assertEquals(Offset.Zero, NavigationOnlyPageConnection.onPreScroll(movement, NestedScrollSource.UserInput))
    }

    @Test
    fun verticalMovementBypassesHorizontalPager() {
        val connection = HorizontalPageConnection(object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
                error("Vertical drags must go directly to the grid")
        })
        for (distance in listOf(.25f, -1f, 32f)) {
            assertEquals(Offset.Zero, connection.onPreScroll(Offset(0f, distance), NestedScrollSource.UserInput))
        }
    }

    @Test
    fun diagonalMovementPreservesOnlyActualHorizontalConsumption() {
        val connection = HorizontalPageConnection(object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                assertEquals(Offset(-7f, 0f), available)
                assertEquals(NestedScrollSource.UserInput, source)
                return Offset(-3f, 9f)
            }
        })
        assertEquals(Offset(-3f, 0f), connection.onPreScroll(Offset(-7f, 9f), NestedScrollSource.UserInput))
    }
}
