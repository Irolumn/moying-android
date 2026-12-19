package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenPagerBoundsTest {
    @Test fun cacheIsAReachableThirdDestination() {
        val count = LibrarySection.entries.size
        assertEquals(2, pagerTarget(LibrarySection.OFFLINE.ordinal, count))
        assertEquals(1.7f, pagerPosition(1.7f, count), 0f)
        assertEquals(2f, pagerPosition(4f, count), 0f)
        assertEquals(2, pagerTarget(3, count))
    }

    @Test fun homeAndEmptyPagersKeepTheirOwnBounds() {
        assertEquals(1, pagerTarget(2, Theme.PagerMotion.PageCount))
        assertEquals(0, pagerTarget(-1, 2))
        assertEquals(0, pagerTarget(1, 0))
        assertEquals(0f, pagerPosition(-.5f, 3), 0f)
        assertEquals(1f, pagerPosition(1.2f, 2), 0f)
    }
}
