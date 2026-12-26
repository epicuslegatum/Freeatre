package com.github.damontecres.wholphin.ui.detail.series

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.Trailer
import com.github.damontecres.wholphin.ui.FontAwesome
import com.github.damontecres.wholphin.ui.cards.tagText
import com.github.damontecres.wholphin.ui.components.Button
import com.github.damontecres.wholphin.ui.components.ConfirmDeleteDialog
import com.github.damontecres.wholphin.ui.components.QuickDetails
import com.github.damontecres.wholphin.ui.components.TitleOrLogo
import com.github.damontecres.wholphin.ui.components.TrailerDialog
import com.github.damontecres.wholphin.ui.formatDateTime
import com.github.damontecres.wholphin.ui.formatDuration
import com.github.damontecres.wholphin.ui.formatSeasonNumber
import com.github.damontecres.wholphin.ui.roundMinutes
import com.github.damontecres.wholphin.ui.seasonEpisodePadded
import com.github.damontecres.wholphin.ui.timeRemaining
import com.github.damontecres.wholphin.ui.tryRequestFocus
import com.github.damontecres.wholphin.util.ApiRequestPager
import org.jellyfin.sdk.model.extensions.ticks

/**
 * Describes the focused episode, or the [season] while choosing one, with buttons for the series
 *
 * @param episodes the season's episodes, or null if they haven't loaded yet
 */
@Composable
fun SeriesPageHeader(
    series: BaseItem,
    episode: BaseItem?,
    season: BaseItem?,
    episodes: ApiRequestPager<*>?,
    showLogo: Boolean,
    trailers: List<Trailer>,
    discoverSeries: DiscoverItem?,
    canDelete: Boolean,
    onPlay: (BaseItem) -> Unit,
    onClickMore: (BaseItem) -> Unit,
    onClickShuffle: () -> Unit,
    onClickWatched: () -> Unit,
    onClickFavorite: () -> Unit,
    onClickTrailer: (Trailer) -> Unit,
    onClickDiscover: (DiscoverItem) -> Unit,
    onDelete: () -> Unit,
    playFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    buttonsModifier: Modifier = Modifier,
) {
    val resources = LocalResources.current
    val colors = MaterialTheme.colorScheme
    val smallStyle = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 16.sp)

    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier =
            modifier
                .fillMaxWidth(.6f)
                .padding(start = pagePadding, top = 20.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            TitleOrLogo(
                item = series,
                showLogo = showLogo,
                logoHeight = 42.dp,
                modifier = Modifier.weight(1f, fill = false),
            )
            QuickDetails(
                details = series.ui.quickDetails,
                timeRemaining = null,
                textStyle = smallStyle,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier.padding(top = 4.dp).height(20.dp),
        ) {
            val titleStyle = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
            if (season != null) {
                Text(
                    text = season.name ?: season.indexNumber?.let { formatSeasonNumber(it) } ?: "",
                    style = titleStyle,
                    color = colors.primary,
                    maxLines = 1,
                )
            } else if (episode != null) {
                episode.data.seasonEpisodePadded?.let {
                    Text(text = it, style = titleStyle, color = colors.primary, maxLines = 1)
                }
                Text(
                    text = episode.name ?: "",
                    style = titleStyle,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = remember(episode, resources) { episodeDetails(resources, episode) },
                    style = smallStyle,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
        Text(
            text =
                if (season != null) {
                    seasonSummary(resources, season, episodes)
                } else {
                    episode?.data?.overview ?: ""
                },
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = colors.onSurface.copy(alpha = .9f),
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            modifier =
                buttonsModifier
                    .padding(top = 6.dp)
                    .focusProperties {
                        onEnter = {
                            // Rather than whichever is closest
                            if (requestedFocusDirection == FocusDirection.Up) playFocusRequester.tryRequestFocus()
                        }
                    }.focusGroup(),
        ) {
            val remaining =
                episode
                    ?.takeIf { (it.data.userData?.playbackPositionTicks ?: 0) > 0 }
                    ?.data
                    ?.timeRemaining
            HeaderButton(
                icon = R.string.fa_play,
                title =
                    remaining?.let { stringResource(R.string.time_left, resources.formatDuration(it.roundMinutes)) }
                        ?: stringResource(R.string.play),
                alwaysShowTitle = true,
                onClick = { episode?.let(onPlay) },
                modifier = Modifier.focusRequester(playFocusRequester),
            )
            HeaderButton(
                icon = R.string.fa_shuffle,
                title = stringResource(R.string.shuffle),
                onClick = onClickShuffle,
            )
            val played = series.data.userData?.played ?: false
            HeaderButton(
                icon = if (played) R.string.fa_eye else R.string.fa_eye_slash,
                title = stringResource(if (played) R.string.mark_unwatched else R.string.mark_watched),
                onClick = onClickWatched,
            )
            HeaderButton(
                icon = R.string.fa_heart,
                iconColor = if (series.favorite) Color.Red else Color.Unspecified,
                title = stringResource(if (series.favorite) R.string.remove_favorite else R.string.add_favorite),
                onClick = onClickFavorite,
            )
            if (trailers.isNotEmpty()) {
                var showTrailers by remember { mutableStateOf(false) }
                HeaderButton(
                    icon = R.string.fa_film,
                    title = stringResource(if (trailers.size == 1) R.string.play_trailer else R.string.trailers_title),
                    onClick = { if (trailers.size == 1) onClickTrailer(trailers.first()) else showTrailers = true },
                )
                if (showTrailers) {
                    TrailerDialog(
                        onDismissRequest = { showTrailers = false },
                        trailers = trailers,
                        onClick = onClickTrailer,
                    )
                }
            }
            if (discoverSeries != null) {
                HeaderButton(
                    icon = R.string.fa_magnifying_glass_plus,
                    title = stringResource(R.string.discover),
                    onClick = { onClickDiscover(discoverSeries) },
                )
            }
            if (canDelete) {
                var showDelete by remember { mutableStateOf(false) }
                HeaderButton(
                    icon = R.string.fa_trash,
                    title = stringResource(R.string.delete),
                    onClick = { showDelete = true },
                )
                if (showDelete) {
                    ConfirmDeleteDialog(
                        itemTitle = series.title ?: "",
                        onCancel = { showDelete = false },
                        onConfirm = {
                            showDelete = false
                            onDelete()
                        },
                    )
                }
            }
            if (episode != null && episode.wanted == null) {
                HeaderButton(
                    icon = R.string.fa_ellipsis,
                    title = stringResource(R.string.more),
                    onClick = { onClickMore(episode) },
                )
            }
        }
    }
}

private fun episodeDetails(
    resources: Resources,
    episode: BaseItem,
): String =
    listOfNotNull(
        episode.wanted?.tagText(resources) ?: episode.data.premiereDate?.let(::formatDateTime),
        episode.data.runTimeTicks
            ?.ticks
            ?.let { resources.formatDuration(it.roundMinutes) },
    ).joinToString(", ")

private fun seasonSummary(
    resources: Resources,
    season: BaseItem,
    episodes: ApiRequestPager<*>?,
): String {
    if (episodes == null) return ""
    val total = episodes.size
    if (total <= 0) return resources.getString(R.string.season_no_episodes)
    val count = resources.getQuantityString(R.plurals.season_episodes, total, total)
    if (season.wanted != null) return "$count, ${season.wanted.tagText(resources)}"
    val unwatched = season.data.userData?.unplayedItemCount ?: return count
    val watched = (episodes.serverSize - unwatched).coerceAtLeast(0)
    return when {
        watched == 0 -> resources.getString(R.string.season_none_watched, count)
        watched >= total -> resources.getString(R.string.season_all_watched, count)
        else -> resources.getString(R.string.season_watched, count, watched)
    }
}

/**
 * A small icon which shows what it does when focused
 */
@Composable
private fun HeaderButton(
    @StringRes icon: Int,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconColor: Color = Color.Unspecified,
    alwaysShowTitle: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    Button(
        onClick = onClick,
        contentPadding = PaddingValues(0.dp),
        contentHeight = 28.dp,
        interactionSource = interactionSource,
        modifier = modifier,
    ) {
        Text(
            text = stringResource(icon),
            color = iconColor,
            fontSize = 12.sp,
            fontFamily = FontAwesome,
            textAlign = TextAlign.Center,
            modifier = Modifier.width(30.dp),
        )
        AnimatedVisibility(focused || alwaysShowTitle) {
            Text(
                text = title,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 1,
                modifier = Modifier.padding(end = 12.dp),
            )
        }
    }
}
