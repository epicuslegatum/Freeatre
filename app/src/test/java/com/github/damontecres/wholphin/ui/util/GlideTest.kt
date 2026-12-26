package com.github.damontecres.wholphin.ui.util

import org.junit.Assert.assertEquals
import org.junit.Test

class GlideTest {
    /** Items are 100 wide with 10 between them, in a space of 500 */
    private fun distance(
        firstVisible: Int,
        firstOffset: Int,
        index: Int,
        count: Int = 20,
    ) = glideDistance(
        visible = (0..4).map { VisibleItem(firstVisible + it, firstOffset + it * 110, 100) }.filter { it.index < count },
        count = count,
        spacing = 10,
        contentStart = 0,
        contentEnd = 500,
        index = index,
        position = 150,
    )

    @Test
    fun `Puts the item at the position`() {
        assertEquals(70, distance(firstVisible = 5, firstOffset = 0, index = 7))
        assertEquals(-40, distance(firstVisible = 5, firstOffset = 0, index = 6))
    }

    @Test
    fun `Estimates items out of view`() {
        assertEquals(6 * 110 - 150, distance(firstVisible = 5, firstOffset = 0, index = 11))
        assertEquals(-2 * 110 - 150, distance(firstVisible = 5, firstOffset = 0, index = 3))
    }

    @Test
    fun `Stops at the ends`() {
        assertEquals(0, distance(firstVisible = 0, firstOffset = 0, index = 1))
        assertEquals(-30, distance(firstVisible = 0, firstOffset = -30, index = 0))
        assertEquals(40, distance(firstVisible = 15, firstOffset = 0, index = 19))
    }

    @Test
    fun `Short lists stay still`() {
        assertEquals(0, distance(firstVisible = 0, firstOffset = 0, index = 2, count = 3))
    }

    @Test
    fun `Arrives without going past, whatever the frame rate`() {
        val once = Glide(remaining = 100f, velocity = 50f).after(.1f)
        val often = (1..10).fold(Glide(remaining = 100f, velocity = 50f)) { glide, _ -> glide.after(.01f) }
        assertEquals(once.remaining, often.remaining, .01f)
        assertEquals(once.velocity, often.velocity, .1f)

        val path = generateSequence(Glide(remaining = 100f, velocity = 0f)) { it.after(1 / 60f) }.take(60).map { it.remaining }.toList()
        assertEquals(path.sortedDescending(), path)
        assertEquals(0f, path.last(), .1f)
    }
}
