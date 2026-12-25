package com.github.damontecres.wholphin.ui.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class RepeatSectionTest {
    private val duration = 100_000L

    @Test
    fun `Defaults to 30 seconds from the current position`() {
        assertEquals(RepeatSection(20_000, 50_000), RepeatSection.startingAt(20_000, duration))
    }

    @Test
    fun `Stays inside the video when starting near the end`() {
        assertEquals(RepeatSection(90_000, 99_000), RepeatSection.startingAt(90_000, duration))
        assertEquals(RepeatSection(98_000, 99_000), RepeatSection.startingAt(100_000, duration))
    }

    @Test
    fun `Start pushes the end along`() {
        assertEquals(RepeatSection(25_000, 26_000), RepeatSection(10_000, 20_000).moveStart(15_000, duration))
    }

    @Test
    fun `End can not pass the start or the end of the video`() {
        assertEquals(RepeatSection(10_000, 11_000), RepeatSection(10_000, 20_000).moveEnd(-60_000, duration))
        assertEquals(RepeatSection(10_000, 99_000), RepeatSection(10_000, 20_000).moveEnd(500_000, duration))
    }

    @Test
    fun `Start can not go below zero`() {
        assertEquals(RepeatSection(0, 20_000), RepeatSection(10_000, 20_000).moveStart(-60_000, duration))
    }
}
