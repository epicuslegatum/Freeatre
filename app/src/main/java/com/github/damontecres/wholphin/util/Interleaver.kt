package com.github.damontecres.wholphin.util

/**
 * Works out where extra items go among a list from the server, without needing the whole of that list
 *
 * @param before for each extra item, how many of the server's items go before it, or null to put it
 * at the end. Must be in ascending order with nulls last.
 * @param reversed whether the server's list is in the opposite order to the one that [before] is for
 */
class Interleaver(
    private val before: List<Int?>,
    private val reversed: Boolean = false,
) {
    val size: Int get() = before.size

    /**
     * An item's place in one of the two lists. [extra] is null if it's from the server.
     */
    data class Place(
        val extra: Int?,
        val server: Int,
    )

    fun locate(
        index: Int,
        total: Int,
    ): Place {
        val count = countWhere { anchor(it, total) + it < index }
        val isExtra = count < size && anchor(count, total) + count == index
        return Place(if (isExtra) original(count) else null, index - count)
    }

    /**
     * The combined position of an item from the server, or of any extra items directly before it
     */
    fun position(
        server: Int,
        total: Int,
    ): Int = server + countWhere { anchor(it, total) < server }

    /**
     * The combined position of exactly one item from the server
     */
    fun exactPosition(
        server: Int,
        total: Int,
    ): Int = server + countWhere { anchor(it, total) <= server }

    /**
     * The extra items which go after one of the server's
     */
    fun placedAfter(
        server: Int,
        total: Int,
    ): Set<Int> = (0..<size).filter { anchor(it, total) > server }.mapTo(mutableSetOf(), ::original)

    private fun original(displayed: Int) = if (reversed) size - 1 - displayed else displayed

    private fun anchor(
        displayed: Int,
        total: Int,
    ): Int {
        val value = before[original(displayed)]
        return when {
            value == null -> if (reversed) 0 else total
            reversed -> (total - value).coerceIn(0, total)
            else -> value.coerceIn(0, total)
        }
    }

    /**
     * Count how many extra items match, where all those that do come first
     */
    private inline fun countWhere(matches: (Int) -> Boolean): Int {
        var low = 0
        var high = size
        while (low < high) {
            val middle = (low + high) / 2
            if (matches(middle)) low = middle + 1 else high = middle
        }
        return low
    }
}
