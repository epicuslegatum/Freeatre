package com.github.damontecres.wholphin.ui.detail.series

import android.content.Context
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.damontecres.wholphin.data.ChosenStreams
import com.github.damontecres.wholphin.data.ExtrasItem
import com.github.damontecres.wholphin.data.ItemPlaybackRepository
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.DiscoverItem
import com.github.damontecres.wholphin.data.model.ItemPlayback
import com.github.damontecres.wholphin.data.model.Person
import com.github.damontecres.wholphin.data.model.Trailer
import com.github.damontecres.wholphin.data.model.WantedSeason
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.services.BackdropService
import com.github.damontecres.wholphin.services.CompanionService
import com.github.damontecres.wholphin.services.ExtrasService
import com.github.damontecres.wholphin.services.FavoriteWatchManager
import com.github.damontecres.wholphin.services.MediaManagementService
import com.github.damontecres.wholphin.services.NavigationManager
import com.github.damontecres.wholphin.services.PeopleFavorites
import com.github.damontecres.wholphin.services.SeerrService
import com.github.damontecres.wholphin.services.ServerReportService
import com.github.damontecres.wholphin.services.StreamChoiceService
import com.github.damontecres.wholphin.services.ThemeSongPlayer
import com.github.damontecres.wholphin.services.TrailerService
import com.github.damontecres.wholphin.services.UserPreferencesService
import com.github.damontecres.wholphin.services.deleteItem
import com.github.damontecres.wholphin.ui.ItemRowFields
import com.github.damontecres.wholphin.ui.SlimItemFields
import com.github.damontecres.wholphin.ui.equalsNotNull
import com.github.damontecres.wholphin.ui.gt
import com.github.damontecres.wholphin.ui.launchDefault
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.ui.letNotEmpty
import com.github.damontecres.wholphin.ui.lt
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.ui.showToast
import com.github.damontecres.wholphin.ui.toBaseItems
import com.github.damontecres.wholphin.util.ApiRequestPager
import com.github.damontecres.wholphin.util.BlockingList
import com.github.damontecres.wholphin.util.DataLoadingState
import com.github.damontecres.wholphin.util.ExceptionHandler
import com.github.damontecres.wholphin.util.ExtraItem
import com.github.damontecres.wholphin.util.GetEpisodesRequestHandler
import com.github.damontecres.wholphin.util.GetItemsRequestHandler
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.successValue
import com.google.common.cache.CacheBuilder
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.showApi
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.SortOrder
import org.jellyfin.sdk.model.api.request.GetEpisodesRequest
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import org.jellyfin.sdk.model.api.request.GetSimilarItemsRequest
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.util.UUID

@HiltViewModel(assistedFactory = SeriesViewModel.Factory::class)
class SeriesViewModel
    @AssistedInject
    constructor(
        private val api: ApiClient,
        @param:ApplicationContext val context: Context,
        val serverRepository: ServerRepository,
        private val navigationManager: NavigationManager,
        private val itemPlaybackRepository: ItemPlaybackRepository,
        private val themeSongPlayer: ThemeSongPlayer,
        private val favoriteWatchManager: FavoriteWatchManager,
        private val peopleFavorites: PeopleFavorites,
        private val trailerService: TrailerService,
        private val extrasService: ExtrasService,
        val streamChoiceService: StreamChoiceService,
        val serverReportService: ServerReportService,
        private val userPreferencesService: UserPreferencesService,
        private val backdropService: BackdropService,
        private val seerrService: SeerrService,
        private val mediaManagementService: MediaManagementService,
        private val companionService: CompanionService,
        @Assisted val seriesId: UUID,
        @Assisted val seasonEpisodeIds: SeasonEpisodeIds?,
    ) : ViewModel() {
        @AssistedFactory
        interface Factory {
            fun create(
                seriesId: UUID,
                seasonEpisodeIds: SeasonEpisodeIds?,
            ): SeriesViewModel
        }

        private val _state = MutableStateFlow(SeriesState())
        val state: StateFlow<SeriesState> = _state

        val position = MutableStateFlow(SeriesOverviewPosition(0, 0))

        private val wanted: Deferred<List<WantedSeason>> =
            viewModelScope.async(WholphinDispatchers.IO) { companionService.getForSeries(seriesId) }

        /**
         * Whether none of a season is in Jellyfin, so asking the server about it would fail
         */
        private suspend fun isWantedSeason(seasonId: UUID): Boolean = wanted.await().any { it.card?.id?.toUUIDOrNull() == seasonId }

        init {
            viewModelScope.launchIO {
                Timber.v("Start")
                addCloseable { themeSongPlayer.stop() }
                val series =
                    try {
                        api.libraryApi
                            .getItem(seriesId)
                            .content
                            .let { BaseItem(it) }
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        Timber.e(ex, "Error fetching series %s", seriesId)
                        _state.update { it.copy(series = DataLoadingState.Error(ex)) }
                        return@launchIO
                    }
                viewModelScope.launchDefault {
                    mediaManagementService.collectCanDelete(flowOf(series)) { canDelete ->
                        _state.update { it.copy(canDeleteSeries = canDelete) }
                    }
                }
                backdropService.submit(series)

                val start =
                    try {
                        val target = seasonEpisodeIds ?: getNextEpisode()
                        val seasons = getSeasons(series, target?.seasonNumber).await()
                        val seasonIndex = findSeason(seasons, target)
                        val season = seasons.getOrNull(seasonIndex)
                        val seasonId = target?.seasonId ?: season?.id
                        val episodes =
                            if (seasonId != null) {
                                loadEpisodesInternal(
                                    seasonId,
                                    target?.seasonNumber ?: season?.indexNumber,
                                    target?.episodeId,
                                    target?.episodeNumber,
                                )
                            } else {
                                EpisodeList.Error(message = "Could not determine season")
                            }
                        Triple(seasons, seasonIndex, episodes)
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        Timber.e(ex, "Exception fetching seasons/episodes for series %s", seriesId)
                        _state.update { it.copy(series = DataLoadingState.Error(ex)) }
                        return@launchIO
                    }
                val (seasons, seasonIndex, episodes) = start
                val remoteTrailers = trailerService.getRemoteTrailers(series)
                position.value =
                    SeriesOverviewPosition(
                        seasonTabIndex = seasonIndex,
                        episodeRowIndex = (episodes as? EpisodeList.Success)?.initialEpisodeIndex ?: 0,
                    )
                _state.update {
                    it.copy(
                        series = DataLoadingState.Success(series),
                        seasons = seasons,
                        episodes = episodes,
                        trailers = remoteTrailers,
                    )
                }

                (episodes as? EpisodeList.Success)?.let {
                    viewModelScope.launchIO { loadSeasonExtras(it.seasonId) }
                }
                viewModelScope.launchIO {
                    trailerService.getLocalTrailers(series).letNotEmpty { localTrailers ->
                        _state.update { it.copy(trailers = localTrailers + remoteTrailers) }
                    }
                }
                viewModelScope.launchIO {
                    val people = peopleFavorites.getPeopleFor(series)
                    _state.update { it.copy(people = people) }
                }
                viewModelScope.launchIO {
                    val extras = extrasService.getExtras(series.id)
                    _state.update { it.copy(extras = extras) }
                }
                viewModelScope.launchIO {
                    try {
                        val collections =
                            api.libraryApi
                                .getItemCollections(
                                    itemId = seriesId,
                                    fields = SlimItemFields,
                                ).toBaseItems()
                        _state.update { it.copy(collections = collections) }
                    } catch (ex: CancellationException) {
                        throw ex
                    } catch (ex: Exception) {
                        Timber.e(ex, "Error fetching collections for series %s", seriesId)
                    }
                }
                viewModelScope.launchIO {
                    val similar =
                        api.libraryApi
                            .getSimilarItems(
                                GetSimilarItemsRequest(
                                    userId = serverRepository.currentUser?.id,
                                    itemId = seriesId,
                                    fields = ItemRowFields,
                                    limit = 25,
                                ),
                            ).content.items
                            .map { BaseItem(it, true) }
                    _state.update { it.copy(similar = similar) }
                }
                viewModelScope.launchIO {
                    val results = seerrService.similar(series).orEmpty()
                    _state.update { it.copy(discovered = results) }
                }
                viewModelScope.launchIO {
                    seerrService.active.collectLatest { active ->
                        val tv =
                            if (active) {
                                try {
                                    seerrService
                                        .getTvSeries(series)
                                        ?.let { seerrService.createDiscoverItem(it) }
                                } catch (ex: Exception) {
                                    Timber.e(ex)
                                    null
                                }
                            } else {
                                null
                            }
                        _state.update { it.copy(discoverSeries = tv) }
                    }
                }
                mediaManagementService.deletedItemFlow
                    .onEach { deletedItem ->
                        if (deletedItem.item.data.seriesId == seriesId) {
                            Timber.d(
                                "Item %s deleted from series %s",
                                deletedItem.item.id,
                                seriesId,
                            )
                            val seasons = getSeasons(series, seasonEpisodeIds?.seasonNumber).await()
                            _state.update { it.copy(seasons = seasons) }
                        }
                    }.catch { ex ->
                        Timber.e(ex, "Error refreshing after deleted item")
                    }.launchIn(viewModelScope)
            }
        }

        fun onResumePage() {
            state.value.series.successValue?.let { item ->
                viewModelScope.launchDefault { backdropService.submit(item) }
                viewModelScope.launchDefault {
                    themeSongPlayer.playThemeFor(seriesId)
                }
            }
        }

        /**
         * The episode to continue the series from, or null if it's finished or hasn't been started
         */
        private suspend fun getNextEpisode(): SeasonEpisodeIds? =
            try {
                api.showApi
                    .getNextUp(seriesId = seriesId)
                    .content.items
                    .firstOrNull()
                    ?.let { next ->
                        next.seasonId?.let { SeasonEpisodeIds(it, next.parentIndexNumber, next.id, next.indexNumber) }
                    }
            } catch (ex: ApiClientException) {
                Timber.w(ex, "Could not get next up for series %s", seriesId)
                null
            }

        private suspend fun findSeason(
            seasons: ApiRequestPager<*>,
            target: SeasonEpisodeIds?,
        ): Int =
            if (target != null) {
                findIndexByNumberOrIdFast(
                    targetNum = target.seasonNumber,
                    targetId = target.seasonId,
                    list = seasons,
                    parentId = null,
                    parentIndex = null,
                )
            } else {
                // Specials are listed first, but aren't where to start
                seasons.indexOfBlocking { (it?.indexNumber ?: 0) > 0 }
            }.coerceAtLeast(0)

        /**
         * Find the first episode that's in the library and hasn't been watched, or else the very first
         */
        private suspend fun findFirstToWatch(episodes: ApiRequestPager<*>): Int {
            for (index in 0 until minOf(episodes.size, episodes.pageSize)) {
                val episode = episodes.getBlocking(index)
                if (episode != null && episode.wanted == null && episode.data.userData?.played != true) return index
            }
            return 0
        }

        private var seasonJob: Job? = null

        /**
         * Show a different season's episodes. The current ones stay until they've loaded.
         */
        fun selectSeason(index: Int) {
            if (index == position.value.seasonTabIndex) return
            val season = state.value.seasons.getOrNull(index) ?: return
            seasonJob?.cancel()
            val loaded = (state.value.episodes as? EpisodeList.Success)?.takeIf { it.seasonId == season.id }
            position.value = SeriesOverviewPosition(index, loaded?.initialEpisodeIndex ?: 0)
            _state.update { it.copy(loadingSeason = loaded == null) }
            if (loaded != null) return
            seasonJob =
                viewModelScope.launchIO {
                    // Don't load every season while moving past them
                    delay(200)
                    val episodes =
                        try {
                            loadEpisodesInternal(season.id, season.indexNumber, null, null)
                        } catch (ex: CancellationException) {
                            throw ex
                        } catch (ex: Exception) {
                            Timber.e(ex, "Error loading episodes for season %s", season.id)
                            EpisodeList.Error(ex)
                        }
                    ensureActive()
                    position.value = SeriesOverviewPosition(index, (episodes as? EpisodeList.Success)?.initialEpisodeIndex ?: 0)
                    _state.update {
                        it.copy(
                            episodes = episodes,
                            loadingSeason = false,
                            peopleInEpisode = PeopleInItem(),
                            seasonExtras = emptyList(),
                        )
                    }
                    loadSeasonExtras(season.id)
                }
        }

        private suspend fun loadSeasonExtras(seasonId: UUID) {
            if (isWantedSeason(seasonId)) return
            val extras = extrasService.getExtras(seasonId)
            _state.update { it.copy(seasonExtras = extras) }
        }

        /**
         * Update what's been watched, staying on the same episode
         */
        fun reloadEpisodes() {
            val current = state.value.episodes as? EpisodeList.Success ?: return
            if (state.value.loadingSeason) return
            val season = state.value.seasons.getOrNull(position.value.seasonTabIndex)
            seasonJob?.cancel()
            seasonJob =
                viewModelScope.launchIO {
                    val episodes = loadEpisodesInternal(current.seasonId, season?.indexNumber, null, null)
                    ensureActive()
                    _state.update { it.copy(episodes = episodes) }
                }
        }

        fun refresh() {
            state.value.series.successValue?.let { item ->
                viewModelScope.launchIO {
                    (state.value.seasons as? ApiRequestPager<*>)?.refresh()
                }
            }
        }

        fun release() {
            themeSongPlayer.stop()
        }

        private fun getSeasons(
            series: BaseItem,
            seasonNum: Int?,
        ): Deferred<ApiRequestPager<*>> =
            viewModelScope.async(WholphinDispatchers.IO) {
                Timber.v("getSeasons for %s", series.id)
                val request =
                    GetItemsRequest(
                        parentId = series.id,
                        recursive = false,
                        includeItemTypes = listOf(BaseItemKind.SEASON),
                        sortBy = listOf(ItemSortBy.INDEX_NUMBER),
                        sortOrder = listOf(SortOrder.ASCENDING),
                        enableUserData = true,
                        fields =
                            listOf(
                                ItemFields.PRIMARY_IMAGE_ASPECT_RATIO,
                                ItemFields.CAN_DELETE,
                            ),
                    )
                val pager =
                    ApiRequestPager(
                        api,
                        request,
                        GetItemsRequestHandler,
                        viewModelScope,
                        pageSize = 20,
                        extras =
                            wanted.await().mapNotNull { season ->
                                season.card?.let { ExtraItem(it.toBaseItem(), it.before) }
                            },
                    ).init(seasonNum ?: 0)
                pager
            }

        private suspend fun loadEpisodesInternal(
            seasonId: UUID,
            seasonNum: Int?,
            episodeId: UUID?,
            episodeNumber: Int?,
        ): EpisodeList {
            val wantedOnly = isWantedSeason(seasonId)
            val wantedEpisodes =
                wanted
                    .await()
                    .firstOrNull { if (wantedOnly) it.card?.id?.toUUIDOrNull() == seasonId else it.existing && it.season == seasonNum }
                    ?.episodes
                    .orEmpty()
            val request =
                GetEpisodesRequest(
                    seriesId = seriesId,
                    seasonId = seasonId,
                    // The server can list missing episodes itself, which would repeat them
                    isMissing = if (wantedEpisodes.isNotEmpty()) false else null,
                    sortBy = ItemSortBy.INDEX_NUMBER,
                    fields =
                        listOf(
                            ItemFields.MEDIA_SOURCES,
                            ItemFields.MEDIA_SOURCE_COUNT,
                            ItemFields.OVERVIEW,
                            ItemFields.CUSTOM_RATING,
                            ItemFields.PRIMARY_IMAGE_ASPECT_RATIO,
                            ItemFields.CAN_DELETE,
                            ItemFields.PARENT_ID,
                        ),
                )
            Timber.v(
                "loadEpisodesInternal: episodeId=%s, episodeNumber=%s",
                episodeId,
                episodeNumber,
            )
            val pager =
                ApiRequestPager(
                    api,
                    request,
                    GetEpisodesRequestHandler,
                    viewModelScope,
                    extras = wantedEpisodes.map { ExtraItem(it.toBaseItem(), it.before) },
                    onlyExtras = wantedOnly,
                )
            pager.init(episodeNumber ?: 0)
            val initialIndex =
                if (episodeId != null || episodeNumber != null) {
                    findIndexByNumberOrIdFast(
                        targetNum = episodeNumber,
                        targetId = episodeId,
                        list = pager,
                        parentId = seasonId,
                        parentIndex = seasonNum,
                    ).coerceAtLeast(0)
                } else {
                    findFirstToWatch(pager)
                }
            Timber.v("Loaded ${pager.size} episodes for season $seasonId, initialIndex=$initialIndex")
            return EpisodeList.Success(seasonId, pager, initialIndex)
        }

        fun setWatched(
            itemId: UUID,
            played: Boolean,
            listIndex: Int?,
        ) = viewModelScope.launch(WholphinDispatchers.IO + ExceptionHandler()) {
            favoriteWatchManager.setWatched(itemId, played)
            listIndex?.let {
                refreshEpisode(itemId, listIndex)
            }
        }

        private fun updateSeries() {
            viewModelScope.launchIO {
                try {
                    val series =
                        api.libraryApi
                            .getItem(seriesId)
                            .content
                            .let(::BaseItem)
                    _state.update { it.copy(series = DataLoadingState.Success(series)) }
                    viewModelScope.launchIO {
                        val people = peopleFavorites.getPeopleFor(series)
                        _state.update { it.copy(people = people) }
                    }
                    viewModelScope.launchIO {
                        val seasons = getSeasons(series, null).await()
                        _state.update { it.copy(seasons = seasons) }
                    }
                } catch (ex: Exception) {
                    Timber.e(ex, "Error updating series")
                    showToast(context, "Error updating series")
                }
            }
        }

        fun setFavorite(
            itemId: UUID,
            favorite: Boolean,
            listIndex: Int?,
        ) = viewModelScope.launch(ExceptionHandler() + WholphinDispatchers.IO) {
            favoriteWatchManager.setFavorite(itemId, favorite)
            if (listIndex != null) {
                refreshEpisode(itemId, listIndex)
            } else {
                updateSeries()
            }
        }

        fun setSeasonWatched(
            seasonId: UUID,
            played: Boolean,
        ) = viewModelScope.launch(WholphinDispatchers.IO + ExceptionHandler()) {
            favoriteWatchManager.setWatched(seasonId, played)
            updateSeries()
            reloadEpisodes()
        }

        fun setWatchedSeries(played: Boolean) =
            viewModelScope.launch(ExceptionHandler() + WholphinDispatchers.IO) {
                favoriteWatchManager.setWatched(seriesId, played)
                updateSeries()
                reloadEpisodes()
            }

        fun refreshEpisode(
            itemId: UUID,
            listIndex: Int,
        ) = viewModelScope.launch(ExceptionHandler() + WholphinDispatchers.IO) {
            val eps = state.value.episodes
            if (eps is EpisodeList.Success) {
                eps.episodes.refreshItem(listIndex, itemId)
                _state.update { it.copy(episodes = eps) }
                // The season might now be finished
                refresh()
            }
            // Kind of hack to ensure the backdrop is reloaded if needed
            state.value.series.successValue
                ?.let { backdropService.submit(it) }
        }

        fun navigateTo(destination: Destination) {
            release()
            navigationManager.navigateTo(destination)
        }

        fun goBack() = navigationManager.goBack()

        private var chosenStreamsJob: Job? = null

        fun lookUpChosenTracks(
            itemId: UUID,
            item: BaseItem,
        ) {
            chosenStreamsJob?.cancel()
            chosenStreamsJob =
                viewModelScope.launchIO {
                    val result =
                        itemPlaybackRepository.getSelectedTracks(
                            itemId,
                            item,
                            userPreferencesService.getCurrent(),
                        )
                    _state.update { it.copy(chosenStreams = result) }
                }
        }

        fun savePlayVersion(
            item: BaseItem,
            sourceId: UUID,
        ) {
            viewModelScope.launchIO {
                val prefs = userPreferencesService.getCurrent()
                val result = itemPlaybackRepository.savePlayVersion(item.id, sourceId)
                val chosen =
                    result?.let {
                        itemPlaybackRepository.getChosenItemFromPlayback(item, result, prefs)
                    }
                _state.update { it.copy(chosenStreams = chosen) }
            }
        }

        fun saveTrackSelection(
            item: BaseItem,
            itemPlayback: ItemPlayback?,
            trackIndex: Int,
            type: MediaStreamType,
        ) {
            viewModelScope.launchIO {
                val prefs = userPreferencesService.getCurrent()
                val result =
                    itemPlaybackRepository.saveTrackSelection(
                        item = item,
                        itemPlayback = itemPlayback,
                        trackIndex = trackIndex,
                        type = type,
                    )
                val chosen = itemPlaybackRepository.getChosenItemFromPlayback(item, result, prefs)
                _state.update { it.copy(chosenStreams = chosen) }
            }
        }

        private var peopleInEpisodeJob: Job? = null
        private val peopleInEpisodeCache =
            CacheBuilder
                .newBuilder()
                .maximumSize(25)
                .build<UUID, Deferred<PeopleInItem>>()

        suspend fun lookupPeopleInEpisode(item: BaseItem) {
            peopleInEpisodeJob?.cancel()
            if (state.value.peopleInEpisode.itemId != item.id) {
                _state.update { it.copy(peopleInEpisode = PeopleInItem()) }
                val result =
                    peopleInEpisodeCache
                        .get(item.id) {
                            viewModelScope.async(WholphinDispatchers.IO) {
                                val list =
                                    api.libraryApi
                                        .getItem(item.id)
                                        .content.people
                                        ?.map { Person.fromDto(context, it, api) }
                                        .orEmpty()

                                PeopleInItem(item.id, list)
                            }
                        }
                peopleInEpisodeJob =
                    viewModelScope.launch(ExceptionHandler()) {
                        delay(250)
                        val peopleInEpisode = result.await()
                        _state.update { it.copy(peopleInEpisode = peopleInEpisode) }
                    }
            }
        }

        fun clearChosenStreams(
            item: BaseItem,
            chosenStreams: ChosenStreams?,
        ) {
            viewModelScope.launchIO {
                itemPlaybackRepository.deleteChosenStreams(chosenStreams)
                lookUpChosenTracks(item.id, item)
            }
        }

        fun deleteItem(item: BaseItem) {
            deleteItem(context, mediaManagementService, item) {
                viewModelScope.launchDefault {
                    if (item.type == BaseItemKind.SERIES) {
                        navigationManager.goBack()
                    } else if (item.type == BaseItemKind.SEASON) {
                        state.value.series.successValue?.let { series ->
                            val seasons = getSeasons(series, null).await()
                            if (seasons.isEmpty()) {
                                navigationManager.goBack()
                            } else {
                                _state.update { it.copy(seasons = seasons, episodes = EpisodeList.Loading) }
                                val index = position.value.seasonTabIndex.coerceAtMost(seasons.lastIndex)
                                position.value = SeriesOverviewPosition(-1, 0)
                                selectSeason(index)
                            }
                        }
                    } else {
                        position.value.let { (_, episodeIndex) ->
                            val eps = state.value.episodes as? EpisodeList.Success
                            if (eps != null) {
                                val pager = eps.episodes
                                val lastIndex = pager.lastIndex
                                pager.refreshPagesAfter(episodeIndex)
                                if (pager.isEmpty()) {
                                    navigationManager.goBack()
                                } else {
                                    if (episodeIndex == lastIndex) {
                                        // Deleted last episode, so need to move left
                                        _state.update {
                                            it.copy(
                                                episodes =
                                                    EpisodeList.Success(
                                                        eps.seasonId,
                                                        pager,
                                                        episodeIndex - 1,
                                                    ),
                                            )
                                        }
                                        position.update { it.copy(episodeRowIndex = episodeIndex - 1) }
                                    } else {
                                        _state.update {
                                            it.copy(
                                                episodes =
                                                    EpisodeList.Success(
                                                        eps.seasonId,
                                                        pager,
                                                        episodeIndex,
                                                    ),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        suspend fun canDelete(item: BaseItem): Boolean = mediaManagementService.canDelete(item)

        fun canDelete(
            item: BaseItem,
            appPreferences: AppPreferences,
        ): Boolean = mediaManagementService.canDelete(item, appPreferences)
    }

sealed interface EpisodeList {
    data object Loading : EpisodeList

    data class Error(
        val message: String? = null,
        val exception: Throwable? = null,
    ) : EpisodeList {
        constructor(exception: Throwable) : this(null, exception)
    }

    data class Success(
        val seasonId: UUID,
        val episodes: ApiRequestPager<GetEpisodesRequest>,
        val initialEpisodeIndex: Int,
    ) : EpisodeList
}

data class PeopleInItem(
    val itemId: UUID? = null,
    val people: List<Person> = listOf(),
)

private fun checkNumberOrId(
    targetNum: Int?,
    targetId: UUID?,
    indexNumber: Int?,
    id: UUID?,
): Boolean = equalsNotNull(targetId, id) || equalsNotNull(indexNumber, targetNum)

private fun checkParent(
    parentId: UUID?,
    parentIndex: Int?,
    item: BaseItem?,
) = if (parentId != null || parentIndex != null) {
    equalsNotNull(parentId, item?.data?.parentId) ||
        equalsNotNull(parentIndex, item?.data?.parentIndexNumber)
} else {
    true
}

/**
 * Find the index in the [list] where the item's `indexNumber`==[targetNum] or `id`==[targetId]
 *
 * If the list is smaller than its page size, then the entire dataset is cached and
 * [BlockingList.indexOfBlocking] is used, otherwise this function calls [findIndexByNumberOrId]
 */
suspend fun findIndexByNumberOrIdFast(
    targetNum: Int?,
    targetId: UUID?,
    list: ApiRequestPager<*>,
    parentId: UUID?,
    parentIndex: Int?,
): Int =
    if (list.size <= list.pageSize) {
        Timber.v("Using findIndexByNumberOrIdFast indexOfBlocking method")
        list.indexOfBlocking {
            checkNumberOrId(targetNum, targetId, it?.indexNumber, it?.id) &&
                checkParent(parentId, parentIndex, it)
        }
    } else {
        findIndexByNumberOrId(
            targetNum,
            targetId,
            list as BlockingList<BaseItem?>,
            parentId,
            parentIndex,
        )
    }

/**
 * Find the index in the [list] where the item's `indexNumber`==[targetNum] or `id`==[targetId]
 *
 * This is necessary in cases where items are missing. E.g. if looking for episode 4 but
 * episodes 2 & 3 is missing, then the index in the list for episode 4 will be `1`.
 *
 * @param targetNum the 1-index season or episode number
 * @param targetId the season or episode ID
 *
 * @return the index within [list] that matches, or zero if no match is found
 */
suspend fun findIndexByNumberOrId(
    targetNum: Int?,
    targetId: UUID?,
    list: BlockingList<BaseItem?>,
    parentId: UUID? = null,
    parentIndex: Int? = null,
): Int {
    Timber.v("Using findIndexByNumberOrId")
    // Adjust for 1-based numbers
    val listIndex = targetNum?.minus(1)?.coerceAtLeast(0)
    val index =
        if (targetId != null && (targetNum == null || listIndex !in list.indices)) {
            // No hint info, so have to check everything
            list
                .indexOfBlocking {
                    checkNumberOrId(targetNum, targetId, it?.indexNumber, it?.id)
                }.coerceAtLeast(0)
        } else if (listIndex != null && listIndex in list.indices) {
            searchList(listIndex, targetNum, targetId, list, parentId, parentIndex)
        } else {
            0
        }
    return index
}

private suspend fun searchList(
    listIndex: Int,
    targetNum: Int,
    targetId: UUID?,
    list: BlockingList<BaseItem?>,
    parentId: UUID?,
    parentIndex: Int?,
): Int {
    var index = listIndex
    var item = list.getBlocking(index)
    if ((parentId != null || parentIndex != null) && !checkParent(parentId, parentIndex, item)) {
        var leftIndex = listIndex - 1
        var rightIndex = listIndex + 1
        // Search before & after to find an episode with the right parent
        while (leftIndex in list.indices || rightIndex in list.indices) {
            if (leftIndex in list.indices) {
                val left = list.getBlocking(leftIndex)
                if (checkParent(parentId, parentIndex, left)) {
                    index = leftIndex
                    break
                }
            }
            if (rightIndex in list.indices) {
                val right = list.getBlocking(rightIndex)
                if (checkParent(parentId, parentIndex, right)) {
                    index = rightIndex
                    break
                }
            }
            leftIndex--
            rightIndex++
        }
        // Search for the right episode starting from this new one
        item = list.getBlocking(index)
    }
    val num = item?.indexNumber
    if (num.lt(targetNum)) {
        for (i in listIndex + 1 until list.size) {
            val item = list.getBlocking(i)
            if (checkNumberOrId(targetNum, targetId, item?.indexNumber, item?.id) &&
                checkParent(parentId, parentIndex, item)
            ) {
                return i
            }
        }
        return 0
    } else if (num.gt(targetNum)) {
        for (i in listIndex - 1 downTo 0) {
            val item = list.getBlocking(i)
            if (checkNumberOrId(targetNum, targetId, item?.indexNumber, item?.id) &&
                checkParent(parentId, parentIndex, item)
            ) {
                return i
            }
        }
        return 0
    } else if (checkNumberOrId(targetNum, targetId, item?.indexNumber, item?.id) &&
        checkParent(parentId, parentIndex, item)
    ) {
        return index
    } else {
        return list
            .indexOfBlocking {
                checkNumberOrId(targetNum, targetId, it?.indexNumber, it?.id) &&
                    checkParent(parentId, parentIndex, item)
            }.coerceAtLeast(0)
    }
}

data class SeriesState(
    val series: DataLoadingState<BaseItem> = DataLoadingState.Pending,
    val seasons: List<BaseItem?> = emptyList(),
    val episodes: EpisodeList = EpisodeList.Loading,
    /** Whether a different season has been selected, but [episodes] is still for the last one */
    val loadingSeason: Boolean = false,
    val trailers: List<Trailer> = emptyList(),
    val extras: List<ExtrasItem> = emptyList(),
    val seasonExtras: List<ExtrasItem> = emptyList(),
    val people: List<Person> = emptyList(),
    val similar: List<BaseItem> = emptyList(),
    val collections: List<BaseItem> = emptyList(),
    val canDeleteSeries: Boolean = false,
    val peopleInEpisode: PeopleInItem = PeopleInItem(),
    val discovered: List<DiscoverItem> = emptyList(),
    val discoverSeries: DiscoverItem? = null,
    val chosenStreams: ChosenStreams? = null,
)
