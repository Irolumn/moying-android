package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflineQueueTest {
    @Test fun prioritizingAcrossShowsPreservesRunningAndPausedJobs() {
        val items = listOf(OfflineStatus.DOWNLOADING, OfflineStatus.WAITING, OfflineStatus.PAUSED,
            OfflineStatus.COMPLETED, OfflineStatus.QUEUED, OfflineStatus.FAILED, OfflineStatus.WAITING)
            .mapIndexed { n, status ->
                val film = Movie("$n", "Film $n", "", "", "", "", "", "", "", "", "", 1, 0L)
                OfflineRecord("$n", film, "main", "", 1, 1, "", "https://example.org/$n", status, bytes = 42L)
            }
        val sorted = prioritizePending(items, "6")!!
        assertEquals(listOf(0, 6, 2, 3, 1, 5, 4).map { items[it] }, sorted)
        assertNull(prioritizePending(sorted, "6"))
        assertNull(prioritizePending(sorted, "0"))
        assertEquals(listOf(items[2]), sorted.filter { QueueAction.RESUME.accepts(it.status) })
        assertEquals(listOf(items[5]), sorted.filter { QueueAction.RETRY.accepts(it.status) })
    }
}
