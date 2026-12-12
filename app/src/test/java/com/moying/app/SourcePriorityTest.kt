package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SourcePriorityTest {
    @Test fun recentPlaybackAndResponseTimeMatterButExpiredFailuresDoNot() {
        val now = 2_000_000_000L
        val sites = listOf("unknown", "failed", "slow", "fast", "used", "expired").map { TvBoxSource(it, it, "") }
        val history = listOf("used", "failed").map { WatchHistory("tvbox:$it:42", 1, 60_000, 90_000, now) }
        val checks = listOf(
            SourceCheckResult("failed", SourceAvailability.FAILED, 12, "", now),
            SourceCheckResult("expired", SourceAvailability.FAILED, 1, "", now - 3_600_000),
            SourceCheckResult("slow", SourceAvailability.AVAILABLE, 650, "", now),
            SourceCheckResult("fast", SourceAvailability.AVAILABLE, 150, "", now),
        ).associateBy { it.sourceId }
        assertEquals(listOf("used", "fast", "slow", "unknown", "expired", "failed"),
            prioritizeSources(sites, history, checks, now).map { it.id })
    }
}
