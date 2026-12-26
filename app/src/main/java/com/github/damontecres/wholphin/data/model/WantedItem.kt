package com.github.damontecres.wholphin.data.model

import com.github.damontecres.wholphin.ui.nav.Destination
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.serializer.toUUID
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import java.time.LocalDate

/**
 * Something that Sonarr or Radarr is looking for, so it isn't in Jellyfin yet. Comes from the companion.
 *
 * @param before how many of the server's items go before this one, when sorted in their usual order
 */
@Serializable
data class WantedItem(
    val id: String,
    val kind: WantedKind,
    val title: String,
    val status: WantedStatus,
    val date: String? = null,
    val year: Int? = null,
    val overview: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val show: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val seriesId: String? = null,
    val before: Int? = null,
) {
    val localDate: LocalDate? get() = date?.let(LocalDate::parse)

    /**
     * Convert into an item which can be shown alongside those from the server
     */
    fun toBaseItem(useSeriesForPrimary: Boolean = false): BaseItem =
        BaseItem(
            data =
                BaseItemDto(
                    id = id.toUUID(),
                    type = kind.type,
                    name = title,
                    overview = overview,
                    seriesName = show,
                    seriesId = seriesId?.toUUIDOrNull(),
                    parentIndexNumber = season.takeIf { kind == WantedKind.EPISODE },
                    indexNumber = if (kind == WantedKind.SEASON) season else episode,
                    productionYear = year,
                    premiereDate = localDate?.atStartOfDay(),
                ),
            useSeriesForPrimary = useSeriesForPrimary,
            // Seasons open as usual, to show the episodes that they'll have
            destinationOverride = if (kind == WantedKind.SEASON) null else Destination.Wanted(this),
            wanted = this,
        )
}

@Serializable
enum class WantedKind(
    val type: BaseItemKind,
) {
    @SerialName("film")
    FILM(BaseItemKind.MOVIE),

    @SerialName("show")
    SHOW(BaseItemKind.SERIES),

    @SerialName("season")
    SEASON(BaseItemKind.SEASON),

    @SerialName("episode")
    EPISODE(BaseItemKind.EPISODE),
}

@Serializable
enum class WantedStatus {
    @SerialName("upcoming")
    UPCOMING,

    @SerialName("missing")
    MISSING,

    @SerialName("downloading")
    DOWNLOADING,

    @SerialName("unknown")
    UNKNOWN,
}

/**
 * What a show is missing from one season
 *
 * @param card stands in for the season itself, if none of it is in Jellyfin
 */
@Serializable
data class WantedSeason(
    val season: Int,
    val existing: Boolean,
    val episodes: List<WantedItem>,
    val card: WantedItem? = null,
)
