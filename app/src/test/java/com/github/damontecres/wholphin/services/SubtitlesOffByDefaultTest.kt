package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.SeriesTrackChoiceDao
import com.github.damontecres.wholphin.data.model.ActivationFlag
import com.github.damontecres.wholphin.data.model.ItemPlayback
import com.github.damontecres.wholphin.data.model.JellyfinUserPreferences
import com.github.damontecres.wholphin.data.model.RelativeMediaStream
import com.github.damontecres.wholphin.data.model.SeriesTrackChoice
import com.github.damontecres.wholphin.data.model.SeriesTrackChoiceType
import com.github.damontecres.wholphin.data.model.TrackChoiceParentType
import com.github.damontecres.wholphin.data.model.TrackIndex
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.UserPreferences
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaStream
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.SubtitlePlaybackMode
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class SubtitlesOffByDefaultTest {
    private val dao = mockk<SeriesTrackChoiceDao>(relaxed = true)

    private fun choose(
        vararg subtitles: MediaStream,
        audio: String? = "eng",
        language: String? = null,
        mode: SubtitlePlaybackMode? = SubtitlePlaybackMode.DEFAULT,
        chosen: Int = TrackIndex.UNSPECIFIED,
        remembered: MediaStream? = null,
        preferences: JellyfinUserPreferences? = JellyfinUserPreferences(),
    ): Int? =
        StreamChoiceService(mockServerRepo("", mode, language), dao)
            .chooseSubtitleStream(
                audioStreamLang = audio,
                candidates = subtitles.toList(),
                itemPlayback = ItemPlayback(userId = 1, itemId = UUID(0, 1), subtitleIndex = chosen),
                stc =
                    listOfNotNull(remembered).map {
                        SeriesTrackChoice(
                            userId = 1,
                            itemId = UUID(0, 1),
                            parentId = UUID(0, 2),
                            type = SeriesTrackChoiceType.SUBTITLE,
                            parentType = TrackChoiceParentType.SERIES,
                            stream = RelativeMediaStream(0, it),
                            activation = ActivationFlag.ACTIVATED,
                        )
                    },
                prefs = UserPreferences(AppPreferences.getDefaultInstance(), preferences),
            ).stream
            ?.index

    private val full = subtitle(1, "eng", default = true)

    @Test
    fun `Off even if the file says otherwise`() {
        assertEquals(null, choose(full))
        assertEquals(null, choose(full, language = "eng"))
        assertEquals(null, choose(full, subtitle(2, "eng", external = true), audio = "jpn"))
        assertEquals(null, choose(full, preferences = null))
        assertEquals(null, choose(full, mode = null))
    }

    @Test
    fun `Still shows what's needed`() {
        assertEquals(2, choose(full, subtitle(2, "eng", forced = true)))
        assertEquals(2, choose(full, subtitle(2, "eng", title = "Signs & Songs")))
        assertEquals(2, choose(full, subtitle(2, "eng", title = "English [Forced]"), audio = "jpn", language = "eng"))
        assertEquals(2, choose(full, subtitle(2, null, forced = true)))
        // The preferred language before the one being spoken
        assertEquals(3, choose(subtitle(2, "eng", forced = true), subtitle(3, "fre", forced = true), language = "fre"))
    }

    @Test
    fun `Doesn't guess`() {
        assertEquals(null, choose(subtitle(2, "spa", forced = true)))
        for (title in listOf("Full + Signs", "Dialogue and signs", "Non-Forced", "Songs", "Reinforced")) {
            assertEquals(title, null, choose(subtitle(2, "eng", title = title)))
        }
    }

    @Test
    fun `Other choices still win`() {
        assertEquals(1, choose(full, mode = SubtitlePlaybackMode.ALWAYS))
        assertEquals(1, choose(full, chosen = 1))
        assertEquals(null, choose(subtitle(2, "eng", forced = true), chosen = TrackIndex.DISABLED))
        assertEquals(null, choose(subtitle(2, "eng", forced = true), mode = SubtitlePlaybackMode.NONE))
    }

    @Test
    fun `Remembers for the rest of the show`() {
        assertEquals(1, choose(full, remembered = subtitle(5, "eng")))
        assertEquals(1, choose(subtitle(1, null), remembered = subtitle(5, null)))
        // Not the one for signs just because it's in the same place
        val signs = listOf(subtitle(0, "eng", forced = true), subtitle(0, "eng", title = "Signs"))
        signs.forEach { assertEquals(1, choose(it, subtitle(1, "eng"), remembered = subtitle(5, "eng"))) }
        // Back to off if it hasn't got that language
        assertEquals(null, choose(subtitle(1, "spa", default = true), remembered = subtitle(5, "eng")))
    }

    @Test
    fun `Films don't affect each other`() =
        runTest {
            val service = StreamChoiceService(mockServerRepo("", SubtitlePlaybackMode.DEFAULT, null), dao)
            val film = BaseItemDto(id = UUID(0, 1), type = BaseItemKind.MOVIE, parentId = UUID(0, 9))
            service.saveSeriesTrackChoice(film, MediaStreamType.SUBTITLE, RelativeMediaStream(0, full))
            assertEquals(emptyList<SeriesTrackChoice>(), service.getSeriesTrackChoices(film, MediaStreamType.SUBTITLE))
            coVerify(exactly = 0) { dao.save(any<List<SeriesTrackChoice>>()) }
            coVerify(exactly = 0) { dao.getBySeasonId(any(), any(), any()) }
        }
}
