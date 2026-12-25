package com.github.damontecres.wholphin.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.util.UUID

class NextEpisodeChooserTest {
    private val start = LocalDateTime.of(2026, 1, 1, 20, 0)

    /**
     * @param day when the episode was watched, or null if it is unplayed
     */
    private fun episode(
        season: Int?,
        episode: Int,
        day: Long? = null,
    ) = EpisodeProgress(
        id = UUID.randomUUID(),
        season = season,
        episode = episode,
        played = day != null,
        lastPlayed = day?.let { start.plusDays(it) },
    )

    private fun next(vararg episodes: EpisodeProgress) = chooseNextEpisode(episodes.toList())?.let { it.season to it.episode }

    @Test
    fun `Starting at a later season does not go back to the first`() {
        assertEquals(5 to 2, next(episode(1, 1), episode(1, 2), episode(5, 1, day = 1), episode(5, 2)))
    }

    @Test
    fun `A skipped episode in the current season comes first`() {
        assertEquals(2 to 1, next(episode(2, 1), episode(2, 2, day = 1), episode(2, 3)))
    }

    @Test
    fun `The most recently watched season wins, not the highest`() {
        assertEquals(1 to 2, next(episode(1, 1, day = 9), episode(1, 2), episode(4, 1, day = 1), episode(4, 2)))
    }

    @Test
    fun `A finished season moves on past finished seasons`() {
        assertEquals(
            4 to 1,
            next(episode(1, 1), episode(2, 1, day = 5), episode(3, 1, day = 2), episode(4, 1)),
        )
    }

    @Test
    fun `Finishing the last season leaves nothing to offer`() {
        assertNull(next(episode(1, 1), episode(2, 1, day = 1)))
    }

    @Test
    fun `Specials are never offered and do not count as watching`() {
        assertEquals(1 to 2, next(episode(0, 1), episode(0, 2, day = 9), episode(1, 1, day = 1), episode(1, 2)))
        assertNull(next(episode(0, 1, day = 1), episode(1, 1)))
    }

    @Test
    fun `Seasons marked as watched together continue from the last one`() {
        assertEquals(3 to 1, next(episode(1, 1, day = 1), episode(1, 2), episode(2, 1, day = 1), episode(3, 1)))
    }

    @Test
    fun `Episodes without a season still work`() {
        assertEquals(null to 2, next(episode(null, 1, day = 1), episode(null, 2)))
    }

    @Test
    fun `Nothing watched offers nothing`() {
        assertNull(next(episode(1, 1)))
    }
}
