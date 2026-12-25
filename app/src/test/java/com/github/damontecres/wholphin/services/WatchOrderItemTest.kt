package com.github.damontecres.wholphin.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.util.UUID

class WatchOrderItemTest {
    private val start = LocalDateTime.of(1999, 10, 5, 20, 0)
    private val buffy = UUID.randomUUID()
    private val angel = UUID.randomUUID()

    private fun item(
        series: UUID,
        airedDay: Long? = null,
        watchedDay: Long? = null,
        inProgress: Boolean = false,
    ) = WatchOrderItem(
        id = UUID.randomUUID(),
        seriesId = series,
        played = watchedDay != null && !inProgress,
        inProgress = inProgress,
        lastPlayed = watchedDay?.let { start.plusYears(20).plusDays(it) },
        aired = airedDay?.let { start.plusDays(it) },
    )

    @Test
    fun `Continues with the first unplayed item`() {
        assertEquals(1, nextInWatchOrder(listOf(item(buffy, watchedDay = 1), item(angel), item(buffy))))
        assertEquals(0, nextInWatchOrder(listOf(item(buffy), item(angel))))
    }

    @Test
    fun `The item being watched comes first`() {
        val items = listOf(item(buffy, watchedDay = 1), item(angel), item(buffy, watchedDay = 2, inProgress = true))
        assertEquals(2, nextInWatchOrder(items))
    }

    @Test
    fun `An item abandoned earlier does not jump the queue`() {
        val items = listOf(item(buffy, watchedDay = 5), item(angel), item(buffy, watchedDay = 2, inProgress = true))
        assertEquals(1, nextInWatchOrder(items))
    }

    @Test
    fun `A finished watch order has nothing next`() {
        assertNull(nextInWatchOrder(listOf(item(buffy, watchedDay = 1), item(angel, watchedDay = 2))))
        assertNull(nextInWatchOrder(emptyList()))
    }

    @Test
    fun `Series are interleaved by air date`() {
        val b1 = item(buffy, airedDay = 0)
        val b2 = item(buffy, airedDay = 7)
        val b3 = item(buffy, airedDay = 21)
        val a1 = item(angel, airedDay = 0)
        val a2 = item(angel, airedDay = 7)
        val a3 = item(angel, airedDay = 14)
        assertEquals(listOf(b1, a1, b2, a2, a3, b3), sortByAirDate(listOf(b1, b2, b3, a1, a2, a3)))
    }

    @Test
    fun `Items without a date stay after the previous one in their series`() {
        val b1 = item(buffy, airedDay = 0)
        val b2 = item(buffy)
        val b3 = item(buffy, airedDay = 14)
        val a1 = item(angel, airedDay = 7)
        assertEquals(listOf(b1, b2, a1, b3), sortByAirDate(listOf(b1, b2, b3, a1)))
    }
}
