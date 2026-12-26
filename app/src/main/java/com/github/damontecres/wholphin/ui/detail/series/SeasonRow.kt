package com.github.damontecres.wholphin.ui.detail.series

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.ui.cards.ItemCardImage
import com.github.damontecres.wholphin.ui.cards.ItemCardImageType
import com.github.damontecres.wholphin.ui.cards.WatchedIcon
import com.github.damontecres.wholphin.ui.cards.rememberImageUrl
import com.github.damontecres.wholphin.ui.cards.tagText
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.ui.formatSeasonNumber
import com.github.damontecres.wholphin.ui.ifElse
import kotlinx.coroutines.delay

private val posterWidth = 70.dp
internal val posterHeight = 105.dp
internal val pillHeight = 26.dp

/**
 * How far open the posters are. Only [progress] changes on every frame, and it's only read while
 * drawing, so nothing has to be measured again as they open.
 */
@Stable
class SeasonRowState {
    private val animation = Animatable(0f)

    /** Whether it's open or on its way there */
    var expanded by mutableStateOf(false)
        private set

    /** Whether any part of the posters is showing */
    val open by derivedStateOf { expanded || animation.value > 0f }

    val progress: Float get() = animation.value

    suspend fun setFocused(focused: Boolean) {
        // Don't open when just passing through
        if (focused) delay(120)
        expanded = focused
        animation.animateTo(if (focused) 1f else 0f, spring(stiffness = 300f))
    }
}

/**
 * Season names, which grow into posters while choosing one
 *
 * This always takes up the height of just the names. Whatever is below needs moving down by
 * [posterHeight] multiplied by the state's progress.
 */
@Composable
fun SeasonRow(
    state: SeasonRowState,
    seasons: List<BaseItem?>,
    selected: Int,
    hasFocus: Boolean,
    selectedFocusRequester: FocusRequester,
    onFocusSeason: (Int) -> Unit,
    onClickSeason: () -> Unit,
    onLongClickSeason: (BaseItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(hasFocus) { state.setFocused(hasFocus) }
    var loadPosters by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // Ready for when they're needed, but not while the page is still appearing
        delay(500)
        loadPosters = true
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(if (state.open) 12.dp else 4.dp),
        modifier =
            modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
                    layout(placeable.width, (pillHeight + 6.dp).roundToPx()) { placeable.place(0, 0) }
                }
                // Leaves room for the outline of the focused poster
                .horizontalScroll(rememberScrollState())
                .padding(3.dp),
    ) {
        seasons.forEachIndexed { index, season ->
            SeasonItem(
                state = state,
                season = season,
                selected = index == selected,
                showPoster = loadPosters || state.open,
                onClick = onClickSeason,
                onLongClick = { season?.let(onLongClickSeason) },
                modifier =
                    Modifier
                        .ifElse(index == selected, Modifier.focusRequester(selectedFocusRequester))
                        .onFocusChanged { if (it.isFocused) onFocusSeason(index) },
            )
        }
    }
}

@Composable
private fun SeasonItem(
    state: SeasonRowState,
    season: BaseItem?,
    selected: Boolean,
    showPoster: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val name = season?.name ?: season?.indexNumber?.let { formatSeasonNumber(it) } ?: ""
    val open = state.open
    val expanded = state.expanded

    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        interactionSource = interactionSource,
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(0.dp)),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                pressedContainerColor = Color.Transparent,
            ),
        modifier = modifier,
    ) {
        Layout(
            content = {
                Pill(
                    text = name,
                    tag = if (open) null else season?.wanted?.tagText(LocalResources.current),
                    selected = selected && !expanded,
                    focused = focused && !expanded,
                    faded = season?.wanted != null && !focused,
                    bold = selected,
                    horizontalPadding = if (open) 0.dp else 11.dp,
                )
                if (showPoster) {
                    SeasonPoster(
                        season = season,
                        name = name,
                        focused = focused,
                        modifier =
                            Modifier.drawWithContent {
                                clipRect(bottom = size.height * state.progress) { this@drawWithContent.drawContent() }
                            },
                    )
                }
            },
        ) { measurables, _ ->
            val posterSize = IntSize(posterWidth.roundToPx(), posterHeight.roundToPx())
            val pill =
                measurables[0].measure(
                    if (open) Constraints.fixedWidth(posterSize.width) else Constraints(maxWidth = 180.dp.roundToPx()),
                )
            val poster = measurables.getOrNull(1)?.measure(Constraints.fixed(posterSize.width, posterSize.height))
            val width = if (open) posterSize.width else pill.width
            layout(width, pill.height + if (open) posterSize.height else 0) {
                poster?.place((width - posterSize.width) / 2, 0)
                pill.placeWithLayer(0, 0) { translationY = posterSize.height * state.progress }
            }
        }
    }
}

@Composable
private fun SeasonPoster(
    season: BaseItem?,
    name: String,
    focused: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(5.dp)
    Box(
        modifier =
            modifier
                .clip(shape)
                .ifElse(
                    focused,
                    Modifier.border(BorderStroke(2.dp, MaterialTheme.colorScheme.border), shape),
                ),
    ) {
        ItemCardImage(
            type = ItemCardImageType.TV_SEASON,
            imageUrl = rememberImageUrl(season, posterHeight),
            name = name,
            showOverlay = false,
            favorite = false,
            watched = false,
            unwatchedCount = 0,
            watchedPercent = null,
            numberOfVersions = 0,
            useFallbackText = false,
            contentScale = ContentScale.Crop,
            wanted = season?.wanted,
            focused = focused,
            modifier = Modifier.fillMaxSize().padding(if (focused) 2.dp else 0.dp),
        )
        if (season?.data?.userData?.played == true) {
            WatchedIcon(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(14.dp),
            )
        }
    }
}

@Composable
private fun Pill(
    text: String,
    tag: String?,
    selected: Boolean,
    focused: Boolean,
    faded: Boolean,
    bold: Boolean,
    horizontalPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            modifier
                .height(pillHeight)
                .clip(CircleShape)
                .ifElse(selected || focused, Modifier.background(if (focused) colors.onSurface else colors.secondaryContainer))
                .padding(horizontal = horizontalPadding),
    ) {
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = if (bold) FontWeight.Medium else FontWeight.Normal,
            color =
                when {
                    focused -> colors.inverseOnSurface
                    selected -> colors.onSecondaryContainer
                    faded -> colors.onSurfaceVariant.copy(alpha = .5f)
                    else -> colors.onSurfaceVariant
                },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (tag != null) {
            Text(
                text = tag,
                fontSize = 9.sp,
                lineHeight = 12.sp,
                color = if (focused) colors.inverseOnSurface else colors.onSurfaceVariant.copy(alpha = .5f),
            )
        }
    }
}

/**
 * A button that looks like the names of seasons
 */
@Composable
fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 11.dp),
        contentHeight = pillHeight,
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors =
            ClickableSurfaceDefaults.colors(
                containerColor = Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                focusedContainerColor = MaterialTheme.colorScheme.onSurface,
                focusedContentColor = MaterialTheme.colorScheme.inverseOnSurface,
            ),
        modifier = modifier.padding(top = 3.dp),
    ) {
        Text(text = text, fontSize = 12.sp, lineHeight = 16.sp)
    }
}
