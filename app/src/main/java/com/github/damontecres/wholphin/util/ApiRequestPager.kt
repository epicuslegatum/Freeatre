package com.github.damontecres.wholphin.util

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.ui.DEFAULT_PAGE_SIZE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.Response
import org.jellyfin.sdk.api.client.extensions.artistApi
import org.jellyfin.sdk.api.client.extensions.genreApi
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.api.client.extensions.personApi
import org.jellyfin.sdk.api.client.extensions.playlistApi
import org.jellyfin.sdk.api.client.extensions.showApi
import org.jellyfin.sdk.api.client.extensions.studioApi
import org.jellyfin.sdk.api.client.extensions.suggestionApi
import org.jellyfin.sdk.model.api.BaseItemDtoQueryResult
import org.jellyfin.sdk.model.api.GetProgramsDto
import org.jellyfin.sdk.model.api.request.GetAlbumArtistsRequest
import org.jellyfin.sdk.model.api.request.GetArtistsRequest
import org.jellyfin.sdk.model.api.request.GetEpisodesRequest
import org.jellyfin.sdk.model.api.request.GetGenresRequest
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import org.jellyfin.sdk.model.api.request.GetLiveTvChannelsRequest
import org.jellyfin.sdk.model.api.request.GetNextUpRequest
import org.jellyfin.sdk.model.api.request.GetPersonsRequest
import org.jellyfin.sdk.model.api.request.GetPlaylistItemsRequest
import org.jellyfin.sdk.model.api.request.GetRecordingsRequest
import org.jellyfin.sdk.model.api.request.GetResumeItemsRequest
import org.jellyfin.sdk.model.api.request.GetStudiosRequest
import org.jellyfin.sdk.model.api.request.GetSuggestionsRequest
import timber.log.Timber
import java.util.UUID

/**
 * An item to show among those from the server, see [Interleaver]
 */
data class ExtraItem(
    val item: BaseItem,
    val before: Int?,
)

/**
 * A [RequestPager] for Jellyfin server queries
 *
 * @param extras items to add among the server's. Every index given to or returned from this class
 * counts them, so callers don't need to know.
 * @param extrasReversed whether the server's items are in the opposite order to the one [extras] are placed by
 * @param onlyExtras don't ask the server for anything
 */
class ApiRequestPager<T>(
    val api: ApiClient,
    val request: T,
    val requestHandler: RequestHandler<T>,
    scope: CoroutineScope,
    pageSize: Int = DEFAULT_PAGE_SIZE,
    cacheSize: Long = 8,
    private val useSeriesForPrimary: Boolean = false,
    extras: List<ExtraItem> = emptyList(),
    private val extrasReversed: Boolean = false,
    private val onlyExtras: Boolean = false,
) : RequestPager<BaseItem>(scope, pageSize, cacheSize) {
    private class PlacedExtras(
        unsorted: List<ExtraItem>,
        reversed: Boolean,
    ) {
        val items = unsorted.sortedWith(compareBy(nullsLast()) { it.before })
        val interleaver = Interleaver(items.map { it.before }, reversed)
    }

    private var placed by mutableStateOf(PlacedExtras(extras, extrasReversed))
    private val extras get() = placed.items
    private val interleaver get() = placed.interleaver

    /**
     * Change the extra items, without moving the focused one. Any new ones that would go before it are left out.
     *
     * @param focusedIndex a negative number if nothing is on screen yet
     */
    fun updateExtras(
        extras: List<ExtraItem>,
        focusedIndex: Int,
    ) {
        val all = PlacedExtras(extras, extrasReversed)
        if (focusedIndex < 0) {
            placed = all
            return
        }
        val current = placed.items.mapTo(mutableSetOf()) { it.item.id }
        val after = all.interleaver.placedAfter(interleaver.locate(focusedIndex, totalCount).server, totalCount)
        placed = PlacedExtras(all.items.filterIndexed { index, extra -> index in after || extra.item.id in current }, extrasReversed)
    }

    override val size: Int
        get() = if (totalCount < 0) totalCount else totalCount + extras.size

    /**
     * How many of the items are from the server
     */
    val serverSize: Int get() = totalCount

    /**
     * The position to jump to for one of the server's items, including any extra items directly before it
     */
    fun positionOfServerItem(serverIndex: Int): Int = interleaver.position(serverIndex, totalCount)

    /**
     * The position of exactly one of the server's items
     */
    fun exactPositionOfServerItem(serverIndex: Int): Int = interleaver.exactPosition(serverIndex, totalCount)

    override fun get(index: Int): BaseItem? {
        val placed = placed
        if (placed.items.isEmpty() || index !in indices) return super.get(index)
        val place = placed.interleaver.locate(index, totalCount)
        return if (place.extra != null) placed.items[place.extra].item else super.get(place.server)
    }

    override suspend fun getBlocking(index: Int): BaseItem? {
        val placed = placed
        if (placed.items.isEmpty() || index !in indices) return super.getBlocking(index)
        val place = placed.interleaver.locate(index, totalCount)
        return if (place.extra != null) placed.items[place.extra].item else super.getBlocking(place.server)
    }

    override suspend fun init(initialPosition: Int): ApiRequestPager<T> = super.init(initialPosition) as ApiRequestPager<T>

    override suspend fun fetchPage(
        pageNumber: Int,
        includeTotalCount: Boolean,
    ): QueryResult<BaseItem> {
        if (onlyExtras) return QueryResult(emptyList(), 0)
        val newRequest =
            requestHandler.prepare(
                request,
                pageNumber * pageSize,
                pageSize,
                includeTotalCount,
            )
        val result = requestHandler.execute(api, newRequest).content
        val data = mutableListOf<BaseItem>()
        result.items.forEach { data.add(BaseItem(it, useSeriesForPrimary)) }
        return QueryResult(data, result.totalRecordCount)
    }

    suspend fun refreshItem(
        position: Int,
        itemId: UUID,
    ) {
        val place = interleaver.locate(position, totalCount)
        if (place.extra != null) return
        mutex.withLock {
            val item =
                api.libraryApi.getItem(itemId).content.let {
                    BaseItem.from(
                        it,
                        api,
                        useSeriesForPrimary,
                    )
                }
            val pageNumber = place.server / pageSize
            val index = place.server - pageNumber * pageSize
            val page = cachedPages.getIfPresent(pageNumber)
            if (page != null && index in page.indices) {
                page[index] = item
                cachedPages.put(pageNumber, page)
                items = ItemList(totalCount, pageSize, cachedPages.asMap())
            }
        }
    }

    /**
     * Dumps the cache for all the pages at or after the given position and fetches a new page
     */
    suspend fun refreshPagesAfter(position: Int) {
        val serverPosition =
            if (extras.isEmpty()) {
                position
            } else {
                interleaver.locate(position, totalCount).server.coerceIn(0, (totalCount - 1).coerceAtLeast(0))
            }
        val pageNumber = serverPosition / pageSize
        cachedPages.asMap().apply {
            keys.forEach { pageKey ->
                if (pageKey >= pageNumber) {
                    if (DEBUG) Timber.v("refreshPagesAfter: dropping %s", pageKey)
                    remove(pageKey)
                }
            }
        }
        fetchPageBlocking(serverPosition, true)
    }
}

/**
 * Specifies how a [RequestPager] should prepare and execute API calls
 */
@Serializable
sealed interface RequestHandler<T> {
    /**
     * Prepare the given request with the specified parameters (eg which page to fetch)
     */
    fun prepare(
        request: T,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): T

    /**
     * Execute the given request
     */
    suspend fun execute(
        api: ApiClient,
        request: T,
    ): Response<BaseItemDtoQueryResult>

    /**
     * Count the total number of possible results for the request.
     *
     * [request] should be efficient and use `limit = 0` and `enableTotalRecordCount = true`
     */
    suspend fun countMatching(
        api: ApiClient,
        request: T,
    ): Int {
        val result by execute(api, request)
        return result.totalRecordCount
    }
}

@Serializable
object GetItemsRequestHandler : RequestHandler<GetItemsRequest> {
    override fun prepare(
        request: GetItemsRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetItemsRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
            enableTotalRecordCount = enableTotalRecordCount,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetItemsRequest,
    ): Response<BaseItemDtoQueryResult> = api.libraryApi.getItems(request)
}

@Serializable
object GetEpisodesRequestHandler : RequestHandler<GetEpisodesRequest> {
    override fun prepare(
        request: GetEpisodesRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetEpisodesRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetEpisodesRequest,
    ): Response<BaseItemDtoQueryResult> = api.showApi.getEpisodes(request)
}

@Serializable
object GetResumeItemsRequestHandler : RequestHandler<GetResumeItemsRequest> {
    override fun prepare(
        request: GetResumeItemsRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetResumeItemsRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
            enableTotalRecordCount = enableTotalRecordCount,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetResumeItemsRequest,
    ): Response<BaseItemDtoQueryResult> = api.libraryApi.getResumeItems(request)
}

@Serializable
object GetNextUpRequestHandler : RequestHandler<GetNextUpRequest> {
    override fun prepare(
        request: GetNextUpRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetNextUpRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
            enableTotalRecordCount = enableTotalRecordCount,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetNextUpRequest,
    ): Response<BaseItemDtoQueryResult> = api.showApi.getNextUp(request)
}

@Serializable
object GetSuggestionsRequestHandler : RequestHandler<GetSuggestionsRequest> {
    override fun prepare(
        request: GetSuggestionsRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetSuggestionsRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
            enableTotalRecordCount = enableTotalRecordCount,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetSuggestionsRequest,
    ): Response<BaseItemDtoQueryResult> = api.suggestionApi.getSuggestions(request)
}

@Serializable
object GetPlaylistItemsRequestHandler : RequestHandler<GetPlaylistItemsRequest> {
    override fun prepare(
        request: GetPlaylistItemsRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetPlaylistItemsRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetPlaylistItemsRequest,
    ): Response<BaseItemDtoQueryResult> = api.playlistApi.getPlaylistItems(request)
}

@Serializable
object GetGenresRequestHandler : RequestHandler<GetGenresRequest> {
    override fun prepare(
        request: GetGenresRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetGenresRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
            enableTotalRecordCount = enableTotalRecordCount,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetGenresRequest,
    ): Response<BaseItemDtoQueryResult> = api.genreApi.getGenres(request)
}

@Serializable
object GetProgramsDtoHandler : RequestHandler<GetProgramsDto> {
    override fun prepare(
        request: GetProgramsDto,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetProgramsDto =
        request.copy(
            startIndex = startIndex,
            limit = limit,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetProgramsDto,
    ): Response<BaseItemDtoQueryResult> = api.liveTvApi.getPrograms(request)
}

@Serializable
object GetPersonsHandler : RequestHandler<GetPersonsRequest> {
    override fun prepare(
        request: GetPersonsRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetPersonsRequest =
        request.copy(
//                startIndex = startIndex,
            limit = limit,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetPersonsRequest,
    ): Response<BaseItemDtoQueryResult> = api.personApi.getPersons((request))
}

@Serializable
object GetStudiosRequestHandler : RequestHandler<GetStudiosRequest> {
    override fun prepare(
        request: GetStudiosRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetStudiosRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
            enableTotalRecordCount = enableTotalRecordCount,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetStudiosRequest,
    ): Response<BaseItemDtoQueryResult> = api.studioApi.getStudios(request)
}

@Serializable
object GetRecordingsRequestHandler : RequestHandler<GetRecordingsRequest> {
    override fun prepare(
        request: GetRecordingsRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetRecordingsRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
            enableTotalRecordCount = enableTotalRecordCount,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetRecordingsRequest,
    ): Response<BaseItemDtoQueryResult> = api.liveTvApi.getRecordings(request)
}

@Serializable
object GetLiveTvChannelsRequestHandler : RequestHandler<GetLiveTvChannelsRequest> {
    override fun prepare(
        request: GetLiveTvChannelsRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetLiveTvChannelsRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
//                enableTotalRecordCount = enableTotalRecordCount,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetLiveTvChannelsRequest,
    ): Response<BaseItemDtoQueryResult> = api.liveTvApi.getLiveTvChannels(request)
}

@Serializable
object GetArtistsHandler : RequestHandler<GetArtistsRequest> {
    override fun prepare(
        request: GetArtistsRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetArtistsRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetArtistsRequest,
    ): Response<BaseItemDtoQueryResult> = api.artistApi.getArtists((request))
}

@Serializable
object GetAlbumArtistsHandler : RequestHandler<GetAlbumArtistsRequest> {
    override fun prepare(
        request: GetAlbumArtistsRequest,
        startIndex: Int,
        limit: Int,
        enableTotalRecordCount: Boolean,
    ): GetAlbumArtistsRequest =
        request.copy(
            startIndex = startIndex,
            limit = limit,
        )

    override suspend fun execute(
        api: ApiClient,
        request: GetAlbumArtistsRequest,
    ): Response<BaseItemDtoQueryResult> = api.artistApi.getAlbumArtists(request)
}

val requestSerializersModule =
    SerializersModule {
        polymorphic(Any::class) {
            subclass(GetItemsRequest::class)
            subclass(GetEpisodesRequest::class)
            subclass(GetResumeItemsRequest::class)
            subclass(GetNextUpRequest::class)
            subclass(GetSuggestionsRequest::class)
            subclass(GetPlaylistItemsRequest::class)
            subclass(GetGenresRequest::class)
            subclass(GetProgramsDto::class)
            subclass(GetPersonsRequest::class)
            subclass(GetStudiosRequest::class)
            subclass(GetRecordingsRequest::class)
            subclass(GetLiveTvChannelsRequest::class)
            subclass(GetArtistsRequest::class)
            subclass(GetAlbumArtistsRequest::class)
        }
    }
