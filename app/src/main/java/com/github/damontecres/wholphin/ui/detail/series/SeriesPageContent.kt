package com.github.damontecres.wholphin.ui.detail.series

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.Person
import com.github.damontecres.wholphin.data.model.Trailer
import com.github.damontecres.wholphin.ui.AspectRatios
import com.github.damontecres.wholphin.ui.cards.BannerCard
import com.github.damontecres.wholphin.ui.cards.ExtrasRow
import com.github.damontecres.wholphin.ui.cards.ItemRow
import com.github.damontecres.wholphin.ui.cards.PersonRow
import com.github.damontecres.wholphin.ui.cards.SeasonCard
import com.github.damontecres.wholphin.ui.components.ErrorMessage
import com.github.damontecres.wholphin.ui.discover.DiscoverRow
import com.github.damontecres.wholphin.ui.discover.DiscoverRowData
import com.github.damontecres.wholphin.ui.enableMarquee
import com.github.damontecres.wholphin.ui.ifElse
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.playback.isDown
import com.github.damontecres.wholphin.ui.playback.isPlayKeyUp
import com.github.damontecres.wholphin.ui.rememberInt
import com.github.damontecres.wholphin.ui.tryRequestFocus
import com.github.damontecres.wholphin.ui.util.ResStringProvider
import com.github.damontecres.wholphin.util.DataLoadingState
import com.github.damontecres.wholphin.util.DiscoverRequestType
import kotlinx.coroutines.launch
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.PersonKind

private const val COLUMNS = 6
internal val pagePadding = 16.dp
private val gridSpacing = 12.dp

/**
 * The parts of the page which can have focus. The ones from [CAST] are below the episodes, in this order.
 */
private enum class Section {
    HEADER,
    SEASONS,
    LINKS,
    EPISODES,
    CAST,
    GUEST_STARS,
    EXTRAS,
    COLLECTIONS,
    SIMILAR,
    DISCOVER,
}

@Composable
fun SeriesPageContent(
    series: BaseItem,
    state: SeriesState,
    position: SeriesOverviewPosition,
    focusedEpisode: BaseItem?,
    showLogo: Boolean,
    onSelectSeason: (Int) -> Unit,
    onFocusEpisode: (Int) -> Unit,
    onPlay: (BaseItem) -> Unit,
    onLongClick: (BaseItem) -> Unit,
    onClickMore: (BaseItem) -> Unit,
    onClickShuffle: () -> Unit,
    onClickWatched: () -> Unit,
    onClickFavorite: () -> Unit,
    onClickTrailer: (Trailer) -> Unit,
    onDelete: () -> Unit,
    navigateTo: (Destination) -> Unit,
    onLongClickPerson: (Person) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val requesters = remember { Section.entries.associateWith { FocusRequester() } }

    // Where to return to after going to another page
    var lastSection by rememberInt(Section.EPISODES.ordinal)
    var focusedSection by remember { mutableStateOf<Section?>(null) }

    // Passing the other seasons to get to the links shouldn't change which one is showing
    var seasonBefore by rememberInt(position.seasonTabIndex)

    fun Modifier.section(section: Section) =
        onFocusChanged {
            if (it.hasFocus) {
                if (section == Section.SEASONS && focusedSection != Section.SEASONS) {
                    seasonBefore = position.seasonTabIndex
                } else if (section == Section.LINKS && focusedSection == Section.SEASONS) {
                    onSelectSeason(seasonBefore)
                }
                focusedSection = section
                if (section != Section.LINKS) lastSection = section.ordinal
            }
        }

    /** What to focus on might not be on screen for a few frames */
    suspend fun focusOn(section: Section) {
        repeat(20) {
            withFrameNanos {}
            requesters.getValue(section).tryRequestFocus()
            if (focusedSection == section) return
        }
    }

    LaunchedEffect(Unit) {
        val section = Section.entries[lastSection]
        focusOn(section)
        // Such as if there aren't any episodes
        if (focusedSection == null) focusOn(Section.HEADER)
    }

    // Doesn't change, so that the cards don't need updating when something else does
    val currentOnLongClick by rememberUpdatedState(onLongClick)
    val onLongClickEpisode = remember { { item: BaseItem -> currentOnLongClick(item) } }

    val episodeList = state.episodes as? EpisodeList.Success
    val episodes = episodeList?.episodes.orEmpty()
    val guestStars =
        remember(state.peopleInEpisode) {
            state.peopleInEpisode.people.filter { it.type == PersonKind.GUEST_STAR }
        }
    val extras = remember(state.extras, state.seasonExtras) { (state.seasonExtras + state.extras).distinct() }
    val sections =
        buildList {
            if (state.people.isNotEmpty()) add(Section.CAST)
            if (guestStars.isNotEmpty()) add(Section.GUEST_STARS)
            if (extras.isNotEmpty()) add(Section.EXTRAS)
            if (state.collections.isNotEmpty()) add(Section.COLLECTIONS)
            if (state.similar.isNotEmpty()) add(Section.SIMILAR)
            if (state.discovered.isNotEmpty()) add(Section.DISCOVER)
        }
    val episodeRows = (episodes.size + COLUMNS - 1) / COLUMNS

    val listState =
        key(episodeList?.seasonId) {
            rememberLazyListState((episodeList?.initialEpisodeIndex ?: 0) / COLUMNS)
        }
    val currentListState by rememberUpdatedState(listState)

    // Going to the episodes has to wait for them to load
    var goToEpisodes by remember { mutableStateOf(false) }
    LaunchedEffect(goToEpisodes, state.loadingSeason) {
        if (goToEpisodes && !state.loadingSeason) {
            focusOn(Section.EPISODES)
            goToEpisodes = false
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        SeriesPageHeader(
            series = series,
            episode = focusedEpisode,
            season = state.seasons.getOrNull(position.seasonTabIndex).takeIf { focusedSection == Section.SEASONS },
            episodes = episodeList?.episodes.takeIf { !state.loadingSeason },
            showLogo = showLogo,
            trailers = state.trailers,
            discoverSeries = state.discoverSeries,
            canDelete = state.canDeleteSeries,
            onPlay = onPlay,
            onClickMore = onClickMore,
            onClickShuffle = onClickShuffle,
            onClickWatched = onClickWatched,
            onClickFavorite = onClickFavorite,
            onClickTrailer = onClickTrailer,
            onClickDiscover = { navigateTo(Destination.DiscoveredItem(it)) },
            onDelete = onDelete,
            playFocusRequester = requesters.getValue(Section.HEADER),
            buttonsModifier = Modifier.section(Section.HEADER),
        )

        val seasonRowState = remember { SeasonRowState() }
        val selectedSeason = requesters.getValue(Section.SEASONS)
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = pagePadding, end = pagePadding, top = 12.dp)
                    .focusProperties {
                        onEnter = {
                            if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) {
                                selectedSeason.tryRequestFocus()
                            }
                        }
                    }.focusGroup(),
        ) {
            SeasonRow(
                state = seasonRowState,
                seasons = state.seasons,
                selected = position.seasonTabIndex,
                hasFocus = focusedSection == Section.SEASONS,
                selectedFocusRequester = selectedSeason,
                onFocusSeason = {
                    goToEpisodes = false
                    onSelectSeason(it)
                },
                onClickSeason = { goToEpisodes = true },
                onLongClickSeason = onLongClick,
                modifier =
                    Modifier
                        .weight(1f)
                        .section(Section.SEASONS)
                        .onPreviewKeyEvent {
                            if (state.loadingSeason && isDown(it)) {
                                if (it.type == KeyEventType.KeyDown) goToEpisodes = true
                                true
                            } else {
                                false
                            }
                        },
            )
            listOf(
                Section.CAST to R.string.cast,
                Section.EXTRAS to R.string.extras_title,
                Section.SIMILAR to R.string.more_like_this,
            ).filter { it.first in sections }.forEach { (section, title) ->
                PillButton(
                    text = stringResource(title),
                    modifier = Modifier.section(Section.LINKS),
                    onClick = {
                        scope.launch {
                            currentListState.scrollToItem(episodeRows + sections.indexOf(section))
                            focusOn(section)
                        }
                    },
                )
            }
        }

        val fade = animateFloatAsState(if (state.loadingSeason) .4f else 1f, label = "episodes")
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(top = 4.dp)
                    .graphicsLayer {
                        translationY = posterHeight.toPx() * seasonRowState.progress
                        alpha = fade.value
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
        ) {
            val cardWidth = (maxWidth - pagePadding * 2 - gridSpacing * (COLUMNS - 1)) / COLUMNS
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = pagePadding, end = pagePadding, top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(gridSpacing),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .focusProperties {
                            onEnter = {
                                if (requestedFocusDirection == FocusDirection.Down) {
                                    requesters.getValue(Section.EPISODES).tryRequestFocus()
                                }
                            }
                        }.focusGroup(),
            ) {
                items(count = episodeRows, key = { "episodes$it" }) { row ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(gridSpacing),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .section(Section.EPISODES),
                    ) {
                        for (index in row * COLUMNS until minOf((row + 1) * COLUMNS, episodes.size)) {
                            val episode = episodes.getOrNull(index)
                            EpisodeCard(
                                episode = episode,
                                width = cardWidth,
                                onFocus = { onFocusEpisode(index) },
                                onPlay = onPlay,
                                onLongClick = onLongClickEpisode,
                                modifier =
                                    Modifier.ifElse(
                                        index == position.episodeRowIndex,
                                        Modifier.focusRequester(requesters.getValue(Section.EPISODES)),
                                    ),
                            )
                        }
                    }
                }
                if (episodes.isEmpty()) {
                    item(key = "none") {
                        val error = state.episodes as? EpisodeList.Error
                        if (error != null) {
                            ErrorMessage(error.message, error.exception)
                        } else if (episodeList != null) {
                            Text(
                                text = stringResource(R.string.season_no_episodes),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                items(count = sections.size, key = { sections[it].name }) { index ->
                    val section = sections[index]
                    val rowModifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .section(section)
                            .focusRequester(requesters.getValue(section))
                    val onClickPerson = { person: Person ->
                        navigateTo(Destination.MediaItem(person.id, BaseItemKind.PERSON))
                    }
                    when (section) {
                        Section.HEADER, Section.SEASONS, Section.LINKS, Section.EPISODES -> {}

                        Section.CAST, Section.GUEST_STARS -> {
                            PersonRow(
                                title = if (section == Section.CAST) R.string.cast_and_crew else R.string.guest_stars,
                                people = if (section == Section.CAST) state.people else guestStars,
                                onClick = onClickPerson,
                                onLongClick = { _, person -> onLongClickPerson(person) },
                                cardWidth = 72.dp,
                                titleStyle = sectionTitleStyle,
                                modifier = rowModifier,
                            )
                        }

                        Section.EXTRAS -> {
                            ExtrasRow(
                                extras = extras,
                                onClickItem = { _, extra -> navigateTo(extra.destination) },
                                onLongClickItem = { _, _ -> },
                                cardHeight = 84.dp,
                                titleStyle = sectionTitleStyle,
                                modifier = rowModifier,
                            )
                        }

                        Section.COLLECTIONS, Section.SIMILAR -> {
                            ItemRow(
                                title = stringResource(if (section == Section.SIMILAR) R.string.more_like_this else R.string.collections),
                                titleStyle = sectionTitleStyle,
                                items = if (section == Section.SIMILAR) state.similar else state.collections,
                                onClickItem = { _, item -> navigateTo(item.destination()) },
                                onLongClickItem = { _, item -> onLongClick(item) },
                                cardContent = { _, item, mod, onClick, onLongClickCard ->
                                    SeasonCard(
                                        item = item,
                                        onClick = onClick,
                                        onLongClick = onLongClickCard,
                                        showImageOverlay = true,
                                        imageHeight = 128.dp,
                                        imageWidth = Dp.Unspecified,
                                        modifier = mod,
                                    )
                                },
                                modifier = rowModifier,
                            )
                        }

                        Section.DISCOVER -> {
                            DiscoverRow(
                                row =
                                    DiscoverRowData(
                                        ResStringProvider(R.string.discover),
                                        DataLoadingState.Success(state.discovered),
                                        type = DiscoverRequestType.UNKNOWN,
                                    ),
                                onClickItem = { _, item -> navigateTo(item.destination) },
                                onLongClickItem = { _, _ -> },
                                onCardFocus = {},
                                focusRequester = requesters.getValue(section),
                                modifier = Modifier.section(section),
                            )
                        }
                    }
                }
            }
        }
    }
}

private val sectionTitleStyle: TextStyle
    @Composable
    get() = MaterialTheme.typography.titleMedium.copy(fontSize = 15.sp, lineHeight = 20.sp)

@Composable
private fun EpisodeCard(
    episode: BaseItem?,
    width: Dp,
    onFocus: () -> Unit,
    onPlay: (BaseItem) -> Unit,
    onLongClick: (BaseItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.width(width),
    ) {
        BannerCard(
            name = episode?.name,
            item = episode,
            cardHeight = width / AspectRatios.WIDE,
            aspectRatio = AspectRatios.WIDE,
            imageContentScale = ContentScale.Crop,
            useSeriesForPrimary = false,
            played = episode?.data?.userData?.played ?: false,
            playPercent = episode?.data?.userData?.playedPercentage ?: 0.0,
            onClick = { episode?.let(onPlay) },
            onLongClick = { episode?.let(onLongClick) },
            interactionSource = interactionSource,
            modifier =
                modifier
                    .onFocusChanged { if (it.isFocused) onFocus() }
                    .onKeyEvent {
                        if (episode != null && isPlayKeyUp(it)) {
                            onPlay(episode)
                            true
                        } else {
                            false
                        }
                    },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp)
            Text(
                text = episode?.indexNumber?.toString() ?: "",
                style = style,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = episode?.name ?: "",
                style = style,
                color =
                    if (episode?.wanted != null) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.ifElse(focused, Modifier.enableMarquee(true)),
            )
        }
    }
}
