package com.github.damontecres.wholphin.ui.ambience

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class AmbienceTest {
    private var now = 0L
    private val ambience = Ambience { now }

    private fun pass(seconds: Double) =
        repeat((seconds * 30).toInt()) {
            now += 33
            if (ambience.isNeeded()) ambience.advance(1 / 30.0)
        }

    @Test
    fun `Nothing is drawn without mist or a selected card`() {
        pass(10.0)
        assertFalse(ambience.isNeeded())
        assertEquals(0.0, ambience.drift, 0.0)
    }

    @Test
    fun `Mist stops while moving around, then carries on`() {
        ambience.pace = 1f
        pass(10.0)
        val before = ambience.drift
        assertTrue("$before", before in 8.0..10.0)
        repeat(30) {
            ambience.touch()
            pass(.1)
        }
        val stopped = ambience.drift
        assertTrue("$stopped", stopped - before in .01..0.3)
        assertFalse(ambience.isNeeded())
        pass(5.0)
        assertTrue(ambience.drift > stopped + 3)
    }

    @Test
    fun `Stops when nobody is there`() {
        ambience.pace = 1f
        pass(Ambience.IDLE_MS / 1000.0 + 20)
        assertFalse(ambience.isNeeded())
        ambience.touch()
        pass(2.0)
        assertTrue(ambience.isNeeded())
    }

    @Test
    fun `Breathes between full and the depth`() {
        assertEquals(1f, breath(0.0, .5f), .001f)
        assertEquals(.5f, breath(2.25, .5f), .001f)
        assertEquals(1f, breath(4.5, .5f), .001f)
        assertEquals(1f, breath(1.0, 0f), .001f)
    }

    @Test
    fun `Lights up a dark colour`() {
        for (dark in listOf(0xFF301008, 0xFF001060, 0xFF082010, 0xFF333333)) {
            assertEquals(.4f, Color(dark).lit(.4f, Color.Red).luminance(), .03f)
        }
        val blue = Color(0xFF001060).lit(.4f, Color.Red)
        assertTrue(blue.blue > blue.red && blue.blue > blue.green)
        assertEquals(Color.Red, Color.Black.lit(.4f, Color.Red))
    }

    @Test
    fun `Mist always covers the screen, and moves gently`() {
        val points = FloatArray((CELLS + 1) * (CELLS + 1) * 2)
        val before = FloatArray(points.size)
        for (index in 0..1) {
            for (time in 0..3000 step 7) {
                bendMist(points, index, time.toDouble(), 1920f, 1080f)
                val middle = 960f to 540f
                // Every point around the edge is further out than the corners of the screen
                for (row in 0..CELLS) {
                    for (column in 0..CELLS) {
                        if (row % CELLS != 0 && column % CELLS != 0) continue
                        val i = (row * (CELLS + 1) + column) * 2
                        val x = abs(points[i] - middle.first)
                        val y = abs(points[i + 1] - middle.second)
                        assertTrue("$index $time $x $y", x > 960 || y > 540)
                    }
                }
                bendMist(before, index, time - 1.0, 1920f, 1080f)
                var most = 0f
                for (i in points.indices) most = max(most, abs(points[i] - before[i]))
                assertTrue("$index $time $most", min(most, 80f) == most)
            }
        }
    }
}
