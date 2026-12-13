package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class EpisodeProgressTest {
    @Test fun unfinishedAndFinished() {
        assertEquals(50_000L, EpisodeProgress.parse("50000/100000")!!.resumeAt)
        assertEquals(0L, EpisodeProgress.parse("96000/100000")!!.resumeAt)
        assertFalse(EpisodeProgress(1000, 20_000).watched)
        assertFalse(EpisodeProgress(0, 0).watched)
        assertNull(EpisodeProgress.parse("100/0"))
        assertNull(EpisodeProgress.parse("invalid"))
    }
}
