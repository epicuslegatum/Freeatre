package com.github.damontecres.wholphin.ui.detail.series

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
private val posterHeight = 105.dp
internal val pillHeight = 26.dp

/**
 * Season names, which grow into posters while choosing one
 */
@Composable
fun SeasonRow(
    seasons: List<BaseItem?>,
    selected: Int,
    hasFocus: Boolean,
    selectedFocusRequester: FocusRequester,
    onFocusSeason: (Int) -> Unit,
    onClickSeason: () -> Unit,
    onLongClickSeason: (BaseItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(hasFocus) {
        // Don't open when just passing through
        if (hasFocus) delay(150)
        expanded = hasFocus
    }
    val height by animateDpAsState(if (expanded) posterHeight else 0.dp, tween(220), label = "posters")

    Row(
        horizontalArrangement = Arrangement.spacedBy(if (expanded) 12.dp else 4.dp),
        // Leaves room for the outline of the focused poster
        modifier = modifier.horizontalScroll(rememberScrollState()).padding(3.dp),
    ) {
        seasons.forEachIndexed { index, season ->
            SeasonItem(
                season = season,
                selected = index == selected,
                expanded = expanded,
                height = height,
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
    season: BaseItem?,
    selected: Boolean,
    expanded: Boolean,
    height: Dp,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val name = season?.name ?: season?.indexNumber?.let { formatSeasonNumber(it) } ?: ""
    val wanted = season?.wanted
    val showPoster = height > 0.dp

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
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = if (expanded) Modifier.width(posterWidth) else Modifier.widthIn(max = 180.dp),
        ) {
            if (showPoster) {
                val shape = RoundedCornerShape(5.dp)
                Box(
                    modifier =
                        Modifier
                            .size(posterWidth, height)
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
                        wanted = wanted,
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
            Pill(
                text = name,
                tag = if (expanded) null else wanted?.tagText(LocalResources.current),
                selected = selected && !expanded,
                focused = focused && !expanded,
                faded = wanted != null,
                bold = selected,
                horizontalPadding = if (expanded) 0.dp else 11.dp,
                modifier = Modifier.ifElse(expanded, Modifier.fillMaxWidth()),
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
                    faded -> colors.onSurfaceVariant.copy(alpha = .75f)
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
                color = if (focused) colors.inverseOnSurface else colors.onSurfaceVariant,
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
