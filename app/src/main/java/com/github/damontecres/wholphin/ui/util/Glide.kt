package com.github.damontecres.wholphin.ui.util

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.filter
import kotlin.math.abs
import kotlin.math.exp

/** Lower is slower and softer. The system's own scrolling is about 39, which looks like separate jumps */
private const val SPEED = 15f

/**
 * Turns off the scrolling that normally follows focus, for lists that use [GlideToFocused]
 */
object NoBringIntoViewSpec : BringIntoViewSpec {
    override fun calculateScrollDistance(
        offset: Float,
        size: Float,
        containerSize: Float,
    ): Float = 0f
}

/** For anything that changes size while a list glides, so that they move as one */
val GlideSizeSpec: FiniteAnimationSpec<IntSize> = spring(stiffness = SPEED * SPEED, visibilityThreshold = IntSize.VisibilityThreshold)

/**
 * Follows the focused item in one continuous movement. Moving again partway keeps the speed, instead of starting over.
 *
 * @param focusedIndex the item to follow, or a negative number for none
 * @param position where the start of the item should end up, from the start of the list's content, given its visible size
 */
@Composable
fun GlideToFocused(
    state: LazyListState,
    focusedIndex: () -> Int,
    position: (visibleSize: Int) -> Int,
) {
    val currentFocusedIndex by rememberUpdatedState(focusedIndex)
    val currentPosition by rememberUpdatedState(position)
    LaunchedEffect(state) {
        snapshotFlow { currentFocusedIndex() }
            .filter { it >= 0 }
            .collect {
                state.tryFollow {
                    val visibleSize = state.layoutInfo.run { viewportEndOffset - viewportStartOffset }
                    state.distanceTo(currentFocusedIndex(), currentPosition(visibleSize))
                }
            }
    }
}

/**
 * The same for the rows of a vertical grid. It starts in the right place, and stays there if the grid changes size.
 *
 * @param focusedRow the row to follow, or a negative number for none
 */
@Composable
fun GlideToFocused(
    state: LazyGridState,
    columns: Int,
    focusedRow: () -> Int,
    position: (visibleSize: Int) -> Int,
) {
    val currentColumns by rememberUpdatedState(columns)
    val currentFocusedRow by rememberUpdatedState(focusedRow)
    val currentPosition by rememberUpdatedState(position)
    LaunchedEffect(state) {
        val distance = { state.distanceTo(currentFocusedRow(), currentColumns, currentPosition(state.visibleSize)) }
        var first = true
        snapshotFlow { currentFocusedRow() to state.visibleSize }
            .filter { (row, size) -> row >= 0 && size > 0 }
            .collect {
                if (first) {
                    first = false
                    state.scrollBy(distance())
                } else {
                    state.tryFollow(distance)
                }
            }
    }
}

val LazyGridState.visibleSize: Int get() = layoutInfo.run { viewportEndOffset - viewportStartOffset }

private suspend fun ScrollableState.tryFollow(distance: () -> Float) =
    try {
        follow(distance)
    } catch (ex: CancellationException) {
        // Something else might have scrolled the list, so only stop if the list has gone
        currentCoroutineContext().ensureActive()
    }

/**
 * Scroll until there's no distance left. It's checked on every frame, so it can change on the way.
 */
private suspend fun ScrollableState.follow(distance: () -> Float) {
    if (abs(distance()) < 1f) return
    scroll {
        var glide = Glide(remaining = distance(), velocity = 0f)
        var lastFrame = -1L
        while (abs(glide.remaining) >= .5f || abs(glide.velocity) >= 10f) {
            val seconds =
                withFrameNanos { frame ->
                    // Start moving on the very first frame
                    val nanos = if (lastFrame < 0) 16_000_000L else frame - lastFrame
                    lastFrame = frame
                    (nanos / 1_000_000_000f).coerceIn(0f, .05f)
                }
            val measured = distance()
            // Items are placed on whole pixels, so ignore differences from rounding
            if (abs(measured - glide.remaining) > 1.5f) glide = glide.copy(remaining = measured)
            val next = glide.after(seconds)
            val delta = glide.remaining - next.remaining
            if (abs(delta - scrollBy(delta)) > .5f) return@scroll
            glide = next
        }
        scrollBy(glide.remaining)
    }
}

/**
 * A movement which slows down as it arrives, without going past
 */
internal data class Glide(
    val remaining: Float,
    val velocity: Float,
) {
    /** The exact position of a critically damped spring, so it's the same however long each frame takes */
    fun after(seconds: Float): Glide {
        val decay = exp(-SPEED * seconds)
        val rate = SPEED * remaining - velocity
        return Glide(
            remaining = (remaining + rate * seconds) * decay,
            velocity = (velocity + SPEED * rate * seconds) * decay,
        )
    }
}

private fun LazyListState.distanceTo(
    index: Int,
    position: Int,
): Float {
    val info = layoutInfo
    val visible = info.visibleItemsInfo.map { VisibleItem(it.index, it.offset, it.size) }
    return glideDistance(
        visible = visible,
        count = info.totalItemsCount,
        spacing = info.mainAxisItemSpacing,
        contentStart = 0,
        contentEnd = info.viewportEndOffset - info.afterContentPadding,
        index = index,
        position = position,
    ).toFloat()
}

private fun LazyGridState.distanceTo(
    row: Int,
    columns: Int,
    position: Int,
): Float {
    val info = layoutInfo
    val visible =
        info.visibleItemsInfo
            .groupBy { it.index / columns }
            .map { (row, items) -> VisibleItem(row, items.first().offset.y, items.maxOf { it.size.height }) }
    return glideDistance(
        visible = visible,
        count = (info.totalItemsCount + columns - 1) / columns,
        spacing = info.mainAxisItemSpacing,
        contentStart = 0,
        contentEnd = info.viewportEndOffset - info.afterContentPadding,
        index = row,
        position = position,
    ).toFloat()
}

internal data class VisibleItem(
    val index: Int,
    val offset: Int,
    val size: Int,
)

/**
 * How far to scroll to put an item at [position], stopping at either end of the list
 */
internal fun glideDistance(
    visible: List<VisibleItem>,
    count: Int,
    spacing: Int,
    contentStart: Int,
    contentEnd: Int,
    index: Int,
    position: Int,
): Int {
    if (visible.isEmpty()) return 0
    val averageSize = visible.sumOf { it.size } / visible.size

    fun offsetOf(target: Int): Int {
        visible.firstOrNull { it.index == target }?.let { return it.offset }
        val nearest = if (target < visible.first().index) visible.first() else visible.last()
        return nearest.offset + (target - nearest.index) * (averageSize + spacing)
    }

    val toStart = offsetOf(0) - contentStart
    val lastSize = visible.firstOrNull { it.index == count - 1 }?.size ?: averageSize
    val toEnd = (offsetOf(count - 1) + lastSize - contentEnd).coerceAtLeast(toStart)
    return (offsetOf(index) - position).coerceIn(toStart, toEnd)
}
