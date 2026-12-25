package com.github.damontecres.wholphin.services

import java.time.LocalDateTime
import java.util.UUID

/**
 * The parts of an episode needed to decide what to watch next
 */
data class EpisodeProgress(
    val id: UUID,
    val season: Int?,
    val episode: Int?,
    val played: Boolean,
    val lastPlayed: LocalDateTime?,
)

/**
 * Choose which episode of a series to offer next, ignoring specials (season 0).
 *
 * This is the earliest unplayed episode of the most recently watched season. Once that season is
 * finished, it is the earliest unplayed episode of the following seasons. Earlier seasons are never
 * offered, since a series might be deliberately watched out of order.
 *
 * @return null if nothing has been watched yet or there is nothing left to offer
 */
fun chooseNextEpisode(episodes: List<EpisodeProgress>): EpisodeProgress? {
    val inOrder =
        episodes
            .filter { it.season != 0 }
            .sortedWith(compareBy({ it.season ?: Int.MAX_VALUE }, { it.episode ?: Int.MAX_VALUE }))
    // maxWith keeps the first of equal elements, so reverse to prefer the latest episode when a
    // whole season was marked as watched at once
    val lastWatched =
        inOrder
            .asReversed()
            .filter { it.played }
            .maxWithOrNull(compareBy { it.lastPlayed ?: LocalDateTime.MIN })
            ?: return null
    val currentSeason = lastWatched.season ?: Int.MAX_VALUE
    return inOrder.firstOrNull { !it.played && (it.season ?: Int.MAX_VALUE) >= currentSeason }
}
