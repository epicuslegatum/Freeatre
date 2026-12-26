package com.github.damontecres.wholphin.ui.detail.series

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.github.damontecres.wholphin.R
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.preferences.UserPreferences
import com.github.damontecres.wholphin.services.TrailerService
import com.github.damontecres.wholphin.services.hideableId
import com.github.damontecres.wholphin.ui.components.ConfirmDialog
import com.github.damontecres.wholphin.ui.components.ContextMenu
import com.github.damontecres.wholphin.ui.components.ContextMenuActions
import com.github.damontecres.wholphin.ui.components.ContextMenuDialog
import com.github.damontecres.wholphin.ui.components.ErrorMessage
import com.github.damontecres.wholphin.ui.components.LoadingPage
import com.github.damontecres.wholphin.ui.components.PersonContextActions
import com.github.damontecres.wholphin.ui.data.ItemDetailsDialog
import com.github.damontecres.wholphin.ui.data.ItemDetailsDialogInfo
import com.github.damontecres.wholphin.ui.data.rememberAddToPlaylistDialog
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.util.DataLoadingState
import kotlinx.coroutines.flow.update
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.serializer.toUUID
import java.util.UUID

/**
 * A series with all of its seasons and episodes
 *
 * @param initialSeasonEpisode where to start, or null for wherever they're up to
 */
@Composable
fun SeriesPage(
    preferences: UserPreferences,
    seriesId: UUID,
    initialSeasonEpisode: SeasonEpisodeIds?,
    modifier: Modifier = Modifier,
    viewModel: SeriesViewModel =
        hiltViewModel<SeriesViewModel, SeriesViewModel.Factory>(
            creationCallback = { it.create(seriesId, initialSeasonEpisode) },
        ),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsState()
    val position by viewModel.position.collectAsState()
    val currentPosition by rememberUpdatedState(position)

    var overviewDialog by remember { mutableStateOf<ItemDetailsDialogInfo?>(null) }
    var showContextMenu by remember { mutableStateOf<ContextMenu?>(null) }
    var showWatchConfirmation by remember { mutableStateOf(false) }
    val showPlaylistDialog = rememberAddToPlaylistDialog()

    val focusedEpisode =
        (state.episodes as? EpisodeList.Success)
            ?.takeIf { !state.loadingSeason }
            ?.episodes
            ?.getOrNull(position.episodeRowIndex)
    val currentEpisode by rememberUpdatedState(focusedEpisode)

    // The index is only for refreshing the focused episode
    fun indexOf(itemId: UUID) = currentPosition.episodeRowIndex.takeIf { currentEpisode?.id == itemId }

    val contextActions =
        remember {
            ContextMenuActions(
                navigateTo = viewModel::navigateTo,
                onClickWatch = { itemId, watched ->
                    val index = indexOf(itemId)
                    if (itemId == seriesId) {
                        showWatchConfirmation = true
                    } else if (index != null) {
                        viewModel.setWatched(itemId, watched, index)
                    } else {
                        viewModel.setSeasonWatched(itemId, watched)
                    }
                },
                onClickFavorite = { itemId, favorite ->
                    viewModel.setFavorite(itemId, favorite, indexOf(itemId))
                },
                onClickAddPlaylist = showPlaylistDialog::showFor,
                onSendMediaInfo = viewModel.serverReportService::sendMediaReportFor,
                onDeleteItem = viewModel::deleteItem,
                onChooseVersion = { item, source ->
                    viewModel.savePlayVersion(item, source.id!!.toUUID())
                },
                onChooseTracks = { result ->
                    viewModel.saveTrackSelection(
                        result.item,
                        result.itemPlayback,
                        result.trackIndex,
                        result.streamType,
                    )
                },
                onShowOverview = { overviewDialog = ItemDetailsDialogInfo(it) },
                onClearChosenStreams = { streams ->
                    currentEpisode?.let { viewModel.clearChosenStreams(it, streams) }
                },
                onHidden = { if (it.hideableId == seriesId) viewModel.goBack() },
            )
        }

    // Something might have been watched since last being here
    LaunchedEffect(Unit) {
        viewModel.refresh()
        viewModel.reloadEpisodes()
    }

    LaunchedEffect(focusedEpisode) {
        focusedEpisode?.takeIf { it.wanted == null }?.let {
            viewModel.lookUpChosenTracks(it.id, it)
            viewModel.lookupPeopleInEpisode(it)
        }
    }

    val userDto by viewModel.serverRepository.currentUserDtoFlow.collectAsState(null)

    fun showMenuFor(
        item: BaseItem,
        fromLongClick: Boolean,
    ) {
        val isEpisode = item.id == currentEpisode?.id
        showContextMenu =
            ContextMenu.ForBaseItem(
                fromLongClick = fromLongClick,
                item = item,
                chosenStreams = state.chosenStreams.takeIf { isEpisode },
                // Seasons and episodes are already on this page
                showGoTo = item.type != BaseItemKind.SEASON && item.type != BaseItemKind.EPISODE,
                showStreamChoices = isEpisode,
                canDelete =
                    (item.type == BaseItemKind.SEASON || item.type == BaseItemKind.EPISODE) &&
                        viewModel.canDelete(item, preferences.appPreferences),
                canRemoveContinueWatching = false,
                canRemoveNextUp = false,
                actions = contextActions,
            )
    }

    when (val st = state.series) {
        is DataLoadingState.Error -> {
            ErrorMessage(st, modifier)
        }

        DataLoadingState.Loading,
        DataLoadingState.Pending,
        -> {
            LoadingPage(modifier)
        }

        is DataLoadingState.Success<BaseItem> -> {
            LifecycleResumeEffect(seriesId) {
                viewModel.onResumePage()

                onPauseOrDispose {
                    viewModel.release()
                }
            }
            val series = st.data
            val played = series.data.userData?.played ?: false
            SeriesPageContent(
                series = series,
                state = state,
                position = position,
                focusedEpisode = focusedEpisode,
                showLogo = preferences.appPreferences.interfacePreferences.showLogos,
                onSelectSeason = viewModel::selectSeason,
                onFocusEpisode = { index ->
                    viewModel.position.update { it.copy(episodeRowIndex = index) }
                },
                onPlay = { viewModel.navigateTo(it.playbackDestination()) },
                onLongClick = { item ->
                    if (item.wanted != null) {
                        viewModel.navigateTo(item.wanted.let(Destination::Wanted))
                    } else {
                        showMenuFor(item, true)
                    }
                },
                onClickMore = { showMenuFor(it, false) },
                onClickShuffle = {
                    viewModel.navigateTo(Destination.PlaybackList(itemId = series.id, shuffle = true))
                },
                onClickWatched = { showWatchConfirmation = true },
                onClickFavorite = { viewModel.setFavorite(series.id, !series.favorite, null) },
                onClickTrailer = {
                    TrailerService.onClick(
                        context,
                        it,
                        viewModel::navigateTo,
                        preferences.appPreferences.interfacePreferences.trailerApp,
                    )
                },
                onDelete = { viewModel.deleteItem(series) },
                navigateTo = viewModel::navigateTo,
                onLongClickPerson = {
                    showContextMenu =
                        ContextMenu.ForPerson(
                            fromLongClick = true,
                            person = it,
                            actions =
                                PersonContextActions(
                                    navigateTo = contextActions.navigateTo,
                                    onClickFavorite = contextActions.onClickFavorite,
                                ),
                        )
                },
                modifier = modifier,
            )
            if (showWatchConfirmation) {
                ConfirmDialog(
                    title = series.name ?: "",
                    body =
                        stringResource(if (played) R.string.mark_entire_series_as_unplayed else R.string.mark_entire_series_as_played),
                    onCancel = {
                        showWatchConfirmation = false
                    },
                    onConfirm = {
                        viewModel.setWatchedSeries(!played)
                        showWatchConfirmation = false
                    },
                )
            }
        }
    }
    showContextMenu?.let { contextMenu ->
        ContextMenuDialog(
            onDismissRequest = { showContextMenu = null },
            getMediaSource = viewModel.streamChoiceService::chooseSource,
            contextMenu = contextMenu,
            preferredSubtitleLanguage = userDto?.configuration?.subtitleLanguagePreference,
        )
    }
    overviewDialog?.let { info ->
        ItemDetailsDialog(
            info = info,
            showFilePath = userDto?.policy?.isAdministrator == true,
            onDismissRequest = { overviewDialog = null },
        )
    }
    showPlaylistDialog.Compose()
}
