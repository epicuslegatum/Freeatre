package com.github.damontecres.wholphin.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import com.github.damontecres.wholphin.data.model.CardLook
import com.github.damontecres.wholphin.data.model.HomeRowViewOptions
import com.github.damontecres.wholphin.ui.cards.overhang
import com.github.damontecres.wholphin.ui.tryRequestFocus
import kotlinx.coroutines.delay

/**
 * The shapes of the cards in a grid that's still loading
 */
@Composable
fun PlaceholderGrid(
    viewOptions: ViewOptions,
    modifier: Modifier = Modifier,
) = Placeholder(modifier) { color ->
    val spacing = viewOptions.spacing.dp.toPx()
    val width = (size.width - spacing * (viewOptions.columns - 1)) / viewOptions.columns
    val height = width / viewOptions.aspectRatio.ratio
    val titleHeight =
        when {
            !viewOptions.showTitles -> 0f
            viewOptions.compact -> 33.dp.toPx()
            else -> 52.dp.toPx()
        }
    var y = 16.dp.toPx()
    while (y < size.height) {
        repeat(viewOptions.columns) { column ->
            card(color, Offset(column * (width + spacing), y), Size(width, height))
        }
        y += height + titleHeight + spacing
    }
}

/**
 * Same as above, but for a grid of [com.github.damontecres.wholphin.ui.cards.PosterCard]s
 */
@Composable
fun PlaceholderGrid(
    look: CardLook,
    modifier: Modifier = Modifier,
) = Placeholder(modifier) { color ->
    val spacing = (look.spacing / 2f).dp.toPx()
    val width = (size.width - spacing * (look.columns - 1)) / (look.columns + look.overhang * 2)
    val left = width * look.overhang
    val height = width * look.height / 100
    var y = 16.dp.toPx()
    while (y < size.height) {
        repeat(look.columns) { column ->
            card(color, Offset(left + column * (width + spacing), y), Size(width, height), width * look.corners / 100)
        }
        y += height + spacing
    }
}

/**
 * The shapes of titles and rows of cards that are still loading
 */
@Composable
fun PlaceholderRows(
    viewOptions: HomeRowViewOptions,
    modifier: Modifier = Modifier,
) = Placeholder(modifier) { color ->
    val spacing = viewOptions.spacing.dp.toPx()
    val height = viewOptions.heightDp.dp.toPx()
    val width = height * viewOptions.aspectRatio.ratio
    // Below the space for the focused item's details
    var y = (HeaderUtils.topPadding + HeaderUtils.height + HeaderUtils.bottomPadding).toPx()
    while (y < size.height) {
        card(color, Offset(8.dp.toPx(), y), Size(140.dp.toPx(), 14.dp.toPx()))
        y += 36.dp.toPx()
        var x = spacing
        while (x < size.width) {
            card(color, Offset(x, y), Size(width, height))
            x += width + spacing
        }
        y += height + 16.dp.toPx()
    }
}

private fun DrawScope.card(
    color: Color,
    topLeft: Offset,
    size: Size,
    corner: Float = 8.dp.toPx(),
) = drawRoundRect(color, topLeft, size, CornerRadius(corner))

/**
 * Holds focus until there's something to focus on
 */
@Composable
private fun Placeholder(
    modifier: Modifier,
    draw: DrawScope.(Color) -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        focusRequester.tryRequestFocus()
        // Saved pages open before this, so it doesn't flash
        delay(150)
        visible = true
    }
    val alpha = animateFloatAsState(if (visible) 1f else 0f, tween(300), label = "placeholder")
    val color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .35f)
    Spacer(
        modifier =
            modifier
                .fillMaxSize()
                .focusRequester(focusRequester)
                .focusable()
                .graphicsLayer { this.alpha = alpha.value }
                .clipToBounds()
                .drawBehind { draw(color) },
    )
}
