@file:UseSerializers(
    UUIDSerializer::class,
    LocalDateTimeSerializer::class,
)

package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.ui.SlimItemFields
import com.github.damontecres.wholphin.ui.nav.Destination
import com.github.damontecres.wholphin.util.LocalDateTimeSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.extensions.playlistApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.UpdatePlaylistDto
import org.jellyfin.sdk.model.serializer.UUIDSerializer
import timber.log.Timber
import java.time.LocalDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Watch orders are server playlists, usually mixing several series, that show in Continue Watching
 * as a single entry
 */
@Singleton
class WatchOrderService
    @Inject
    constructor(
        private val api: ApiClient,
        private val displayPreferencesService: DisplayPreferencesService,
    ) {
        /**
         * Get the playlists being used as watch orders and when each was turned on
         */
        suspend fun getWatchOrders(userId: UUID): Map<UUID, LocalDateTime> =
            displayPreferencesService
                .getDisplayPreferences(userId, client = CLIENT)
                .customPrefs[KEY]
                .decode()

        suspend fun setWatchOrder(
            userId: UUID,
            playlistId: UUID,
            enabled: Boolean,
        ) {
            displayPreferencesService.updateDisplayPreferences(userId, client = CLIENT) {
                val current = get(KEY).decode()
                val updated = if (enabled) current + (playlistId to LocalDateTime.now()) else current - playlistId
                put(KEY, Json.encodeToString(WatchOrders(updated)))
            }
        }

        /**
         * Get the next item for each watch order that isn't finished
         */
        suspend fun getEntries(
            userId: UUID,
            useSeriesForPrimary: Boolean,
        ): List<WatchOrderEntry> {
            val watchOrders =
                try {
                    getWatchOrders(userId)
                } catch (ex: ApiClientException) {
                    Timber.e(ex, "Error fetching watch orders")
                    return emptyList()
                }
            return watchOrders.mapNotNull { (playlistId, enabledAt) ->
                try {
                    getEntry(userId, playlistId, enabledAt, useSeriesForPrimary)
                } catch (ex: ApiClientException) {
                    // Such as if the playlist has been deleted
                    Timber.w(ex, "Error fetching watch order %s", playlistId)
                    null
                }
            }
        }

        private suspend fun getEntry(
            userId: UUID,
            playlistId: UUID,
            enabledAt: LocalDateTime,
            useSeriesForPrimary: Boolean,
        ): WatchOrderEntry? {
            val items = getItems(userId, playlistId)
            val progress = items.map { it.toWatchOrderItem() }
            val index = nextInWatchOrder(progress) ?: return null
            // Fetched separately since the full details are only needed for this one
            val next =
                api.playlistApi
                    .getPlaylistItems(
                        playlistId = playlistId,
                        userId = userId,
                        startIndex = index,
                        limit = 1,
                        fields = SlimItemFields,
                        enableUserData = true,
                    ).content.items
                    .firstOrNull() ?: return null
            val positionMs = (next.userData?.playbackPositionTicks ?: 0L) / TICKS_PER_MS
            return WatchOrderEntry(
                item =
                    BaseItem(
                        data = next,
                        useSeriesForPrimary = useSeriesForPrimary,
                        destinationOverride =
                            Destination.PlaybackList(
                                itemId = playlistId,
                                startIndex = index,
                                positionMs = positionMs,
                            ),
                    ),
                lastPlayed = (progress.mapNotNull { it.lastPlayed } + enabledAt).max(),
                itemIds = progress.map { it.id }.toSet(),
                seriesIds = progress.mapNotNull { it.seriesId }.toSet(),
            )
        }

        /**
         * Rearrange a playlist into the order that everything first aired
         */
        suspend fun orderByAirDate(
            userId: UUID,
            playlistId: UUID,
        ) {
            val items = getItems(userId, playlistId).map { it.toWatchOrderItem() }
            api.playlistApi.updatePlaylist(
                playlistId = playlistId,
                data = UpdatePlaylistDto(ids = sortByAirDate(items).map { it.id }),
            )
        }

        private suspend fun getItems(
            userId: UUID,
            playlistId: UUID,
        ): List<BaseItemDto> =
            api.playlistApi
                .getPlaylistItems(
                    playlistId = playlistId,
                    userId = userId,
                    enableUserData = true,
                    enableImages = false,
                ).content.items

        private fun BaseItemDto.toWatchOrderItem() =
            WatchOrderItem(
                id = id,
                seriesId = seriesId,
                played = userData?.played == true,
                inProgress = (userData?.playbackPositionTicks ?: 0L) > 0L,
                lastPlayed = userData?.lastPlayedDate,
                aired = premiereDate,
            )

        private fun String?.decode(): Map<UUID, LocalDateTime> = this?.let { Json.decodeFromString<WatchOrders>(it).value }.orEmpty()

        companion object {
            private const val KEY = "watchOrders"

            // The same for test & release builds, so that switching between them keeps watch orders
            private const val CLIENT = "Freeatre"
            private const val TICKS_PER_MS = 10_000L
        }
    }

/**
 * The next item to watch in a watch order
 */
data class WatchOrderEntry(
    val item: BaseItem,
    val lastPlayed: LocalDateTime,
    val itemIds: Set<UUID>,
    val seriesIds: Set<UUID>,
)

@Serializable
data class WatchOrders(
    val value: Map<UUID, LocalDateTime>,
)
