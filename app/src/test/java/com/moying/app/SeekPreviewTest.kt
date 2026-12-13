package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SeekPreviewTest {
    @Test fun lastFrameIsInsideTimeline() {
        assertEquals(0L, previewTime(1, 0))
        assertEquals(0L, previewTime(-1000, 8000))
        assertEquals(7999L, previewTime(8000, 8000))
        assertEquals(2500L, previewTime(2500, 8000))
    }
}
