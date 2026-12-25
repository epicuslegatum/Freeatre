package com.github.damontecres.wholphin.services

import java.time.LocalDateTime
import java.util.UUID

/**
 * The parts of an item needed to work out its place in a watch order
 */
data class WatchOrderItem(
    val id: UUID,
    val seriesId: UUID?,
    val played: Boolean,
    val inProgress: Boolean,
    val lastPlayed: LocalDateTime?,
    val aired: LocalDateTime?,
)

/**
 * Get the index of the item to watch next: the one in progress if it was the last thing watched,
 * otherwise the first unplayed one.
 *
 * @return null if everything has been watched
 */
fun nextInWatchOrder(items: List<WatchOrderItem>): Int? {
    val latest =
        items
            .withIndex()
            .filter { it.value.lastPlayed != null }
            .maxByOrNull { it.value.lastPlayed!! }
    if (latest?.value?.inProgress == true) return latest.index
    return items.indexOfFirst { !it.played }.takeIf { it >= 0 }
}

/**
 * Interleave items by when they first aired. Items which aired on the same day keep their existing order.
 */
fun sortByAirDate(items: List<WatchOrderItem>): List<WatchOrderItem> {
    // An item without a date follows whatever came before it in its series
    val previous = mutableMapOf<UUID?, LocalDateTime>()
    return items
        .map { item ->
            val aired = item.aired ?: previous[item.seriesId]
            if (aired != null) previous[item.seriesId] = aired
            item to aired?.toLocalDate()
        }.sortedWith(compareBy(nullsLast()) { it.second })
        .map { it.first }
}
