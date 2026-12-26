package com.github.damontecres.wholphin.ui.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameStatsTest {
    @Test
    fun `Counts recent frames`() {
        val stats = FrameStats(lateMs = 33f, windowMs = 1_000)
        stats.add(0, 500f)
        for (n in 1..9) stats.add(1_100L + n, 10f)
        stats.add(1_200, 50f)
        assertEquals(FrameStats.Summary(frames = 10, latePercent = 10, worstMs = 50), stats.summarize())
    }

    @Test
    fun `Showing the summary doesn't count as movement`() {
        val stats = FrameStats(lateMs = 33f)
        assertNull(stats.summarize())
        stats.add(0, 10f)
        assertNull(stats.summarize())
    }
}
