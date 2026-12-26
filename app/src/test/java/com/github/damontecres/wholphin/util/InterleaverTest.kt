package com.github.damontecres.wholphin.util

import org.junit.Assert.assertEquals
import org.junit.Test

class InterleaverTest {
    /** Extra items are letters and the server's are numbers */
    private fun combine(
        total: Int,
        before: List<Int?>,
        reversed: Boolean = false,
    ): String {
        val interleaver = Interleaver(before, reversed)
        return (0..<total + before.size).joinToString("") { index ->
            val place = interleaver.locate(index, total)
            place.extra?.let { ('a' + it).toString() } ?: place.server.toString()
        }
    }

    @Test
    fun `Extra items go in their places`() {
        assertEquals("a01bc2d", combine(3, listOf(0, 2, 2, 3)))
        assertEquals("012ab", combine(3, listOf(null, null)))
        assertEquals("012", combine(3, emptyList()))
        assertEquals("ab", combine(0, listOf(0, 0)))
    }

    @Test
    fun `Positions past the end go at the end`() {
        // Such as when something was just deleted
        assertEquals("01ab", combine(2, listOf(5, 9)))
    }

    @Test
    fun `Reversing mirrors the whole list`() {
        // The server's own items are already reversed, so are numbered from the other end
        assertEquals("d0cb12a", combine(3, listOf(0, 2, 2, 3), reversed = true))
    }

    @Test
    fun `Finds what goes after one of the server's items`() {
        // a01bc2d
        assertEquals(setOf(1, 2, 3), Interleaver(listOf(0, 2, 2, 3)).placedAfter(1, 3))
        assertEquals(setOf(3), Interleaver(listOf(0, 2, 2, 3)).placedAfter(2, 3))
        // d0cb12a
        assertEquals(setOf(0, 1, 2), Interleaver(listOf(0, 2, 2, 3), reversed = true).placedAfter(0, 3))
    }

    @Test
    fun `Positions include the extra items before`() {
        val interleaver = Interleaver(listOf(0, 2, 2, 3))
        // a01bc2d
        assertEquals(listOf(1, 2, 5), listOf(0, 1, 2).map { interleaver.exactPosition(it, 3) })
        assertEquals(listOf(0, 2, 3, 6), listOf(0, 1, 2, 3).map { interleaver.position(it, 3) })
    }
}
