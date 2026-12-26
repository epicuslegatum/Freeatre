package com.github.damontecres.wholphin.ui.detail.series

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import androidx.tv.material3.MaterialTheme
import com.github.damontecres.wholphin.WholphinApplication
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.Person
import com.github.damontecres.wholphin.data.model.WantedItem
import com.github.damontecres.wholphin.data.model.WantedKind
import com.github.damontecres.wholphin.data.model.WantedStatus
import com.github.damontecres.wholphin.ui.LocalImageUrlService
import com.github.damontecres.wholphin.ui.theme.WholphinTheme
import com.github.damontecres.wholphin.util.ApiRequestPager
import com.github.damontecres.wholphin.util.DataLoadingState
import com.github.damontecres.wholphin.util.ExtraItem
import com.github.damontecres.wholphin.util.GetEpisodesRequestHandler
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.PersonKind
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.jellyfin.sdk.model.api.request.GetEpisodesRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

/**
 * Moves around the page with a remote
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@RunWith(RobolectricTestRunner::class)
class SeriesPageTest {
    @get:Rule
    val rule = createComposeRule()

    private var state by mutableStateOf(SeriesState())
    private var position by mutableStateOf(SeriesOverviewPosition(0, 0))
    private val played = mutableListOf<String?>()

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val application = mockk<WholphinApplication>(relaxed = true)
        every { application.resources } returns context.resources
        every { application.getString(any()) } answers { context.getString(firstArg()) }
        mockkObject(WholphinApplication.Companion)
        every { WholphinApplication.instance } returns application
    }

    @After
    fun tearDown() = unmockkObject(WholphinApplication.Companion)

    private fun id(n: Int) = UUID(0, n.toLong())

    private fun season(n: Int) =
        if (n == 4) {
            wanted(400, WantedKind.SEASON, "Season 4", 4, null)
        } else {
            BaseItem(
                BaseItemDto(id = id(n), type = BaseItemKind.SEASON, name = "Season $n", indexNumber = n, userData = userData(n, n < 3)),
            )
        }

    private fun userData(
        n: Int,
        played: Boolean,
        progress: Double? = null,
    ) = UserItemDataDto(
        playbackPositionTicks = if (progress != null) 15_000_000_000 else 0,
        playedPercentage = progress,
        playCount = 0,
        isFavorite = false,
        played = played,
        key = "$n",
        itemId = id(n),
    )

    private fun wanted(
        n: Int,
        kind: WantedKind,
        title: String,
        season: Int,
        episode: Int?,
    ) = WantedItem(
        id = id(n).toString(),
        kind = kind,
        title = title,
        status = if (episode == 9) WantedStatus.MISSING else WantedStatus.UPCOMING,
        date = "2099-03-03",
        season = season,
        episode = episode,
        show = "Lanternfall",
    ).toBaseItem()

    private fun episodes(
        season: Int,
        count: Int,
        initial: Int,
    ): EpisodeList.Success {
        val items =
            (1..count).map { n ->
                val number = season * 1000 + n
                val name = "S${season}E$n"
                if (season == 4 || (season == 3 && n > 8)) {
                    wanted(number, WantedKind.EPISODE, name, season, n)
                } else {
                    BaseItem(
                        BaseItemDto(
                            id = id(number),
                            type = BaseItemKind.EPISODE,
                            name = name,
                            overview = "What happens in $name, told at enough length that it needs a second line on the page. ".repeat(3),
                            parentIndexNumber = season,
                            indexNumber = n,
                            runTimeTicks = 28_800_000_000,
                            userData = userData(number, n <= initial, if (n == initial + 1) 52.0 else null),
                        ),
                    )
                }
            }
        val pager =
            ApiRequestPager(
                mockk(),
                GetEpisodesRequest(seriesId = id(999)),
                GetEpisodesRequestHandler,
                CoroutineScope(Job()),
                extras = items.map { ExtraItem(it, 0) },
                onlyExtras = true,
            )
        runBlocking { pager.init(0) }
        return EpisodeList.Success(id(season), pager, initial)
    }

    private fun show(
        season: Int = 3,
        count: Int = 12,
        initial: Int = 4,
    ) {
        val series = BaseItem(BaseItemDto(id = id(999), type = BaseItemKind.SERIES, name = "Lanternfall", productionYear = 2021))
        state =
            SeriesState(
                series = DataLoadingState.Success(series),
                seasons = (1..4).map(::season),
                episodes = episodes(season, count, initial),
                people =
                    (1..12).map {
                        Person(
                            id = id(5000 + it),
                            name = "Person $it",
                            role = "Role",
                            type = PersonKind.ACTOR,
                            imageUrl = null,
                            favorite = false,
                        )
                    },
                similar = (1..8).map { BaseItem(BaseItemDto(id = id(6000 + it), type = BaseItemKind.SERIES, name = "Similar $it")) },
            )
        position = SeriesOverviewPosition(season - 1, initial)
        rule.setContent {
            WholphinTheme {
                CompositionLocalProvider(
                    LocalImageUrlService provides
                        mockk(relaxed = true) { every { getItemImageUrl(any<BaseItem>(), any(), any(), any(), any()) } returns null },
                ) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        SeriesPageContent(
                            series = series,
                            state = state,
                            position = position,
                            focusedEpisode =
                                (state.episodes as EpisodeList.Success)
                                    .takeIf { !state.loadingSeason }
                                    ?.episodes
                                    ?.getOrNull(position.episodeRowIndex),
                            showLogo = false,
                            onSelectSeason = {
                                if (it != position.seasonTabIndex) {
                                    position = SeriesOverviewPosition(it, 0)
                                    val loaded = (state.episodes as EpisodeList.Success).seasonId
                                    state = state.copy(loadingSeason = loaded != id(it + 1))
                                }
                            },
                            onFocusEpisode = { position = position.copy(episodeRowIndex = it) },
                            onPlay = { played += it.name },
                            onLongClick = {},
                            onClickMore = {},
                            onClickShuffle = {},
                            onClickWatched = {},
                            onClickFavorite = {},
                            onClickTrailer = {},
                            onDelete = {},
                            navigateTo = {},
                            onLongClickPerson = {},
                        )
                    }
                }
            }
        }
        settle()
    }

    private fun finishLoading(
        count: Int,
        initial: Int,
    ) {
        position = position.copy(episodeRowIndex = initial)
        state = state.copy(loadingSeason = false, episodes = episodes(position.seasonTabIndex + 1, count, initial))
        settle()
    }

    private fun settle() {
        rule.mainClock.advanceTimeBy(1_500)
        rule.waitForIdle()
    }

    private fun press(
        first: Key,
        second: Key? = null,
        third: Key? = null,
    ) {
        for (key in listOfNotNull(first, second, third)) {
            rule.onRoot().performKeyInput { pressKey(key) }
            settle()
        }
    }

    private fun assertFocused(text: String) {
        val matching =
            rule
                .onAllNodes(
                    isFocused() and
                        SemanticsMatcher("has $text") {
                            hasText(text, substring = true).matches(it)
                        },
                ).fetchSemanticsNodes()
        val focused = rule.onAllNodes(isFocused()).fetchSemanticsNodes().map { it.config.toString() }
        assertEquals("Expected $text but focused $focused", 1, matching.size)
    }

    private fun picture(name: String) {
        val file = File("build/screenshots/$name.jpg").also { it.parentFile?.mkdirs() }
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
    }

    @Test
    fun `Starts on the next episode`() {
        show()
        picture("watching")
        assertFocused("S3E5")
        press(Key.DirectionCenter)
        assertEquals(listOf<String?>("S3E5"), played)
    }

    @Test
    fun `Starts further down a long season`() {
        show(season = 2, count = 40, initial = 27)
        picture("long")
        assertFocused("S2E28")
        press(Key.DirectionDown)
        assertFocused("S2E34")
        press(Key.DirectionUp, Key.DirectionUp)
        assertFocused("S2E22")
    }

    @Test
    fun `Moves between buttons, seasons and episodes`() {
        show()
        press(Key.DirectionUp)
        assertFocused("Season 3")
        picture("choosing")
        rule.mainClock.autoAdvance = false
        rule.onRoot().performKeyInput {
            keyDown(Key.DirectionDown)
            keyUp(Key.DirectionDown)
        }
        rule.mainClock.advanceTimeBy(130)
        picture("closing")
        rule.mainClock.autoAdvance = true
        press(Key.DirectionUp)
        assertFocused("Season 3")
        press(Key.DirectionUp)
        assertFocused("left")
        press(Key.DirectionDown)
        assertFocused("Season 3")
        press(Key.DirectionDown)
        assertFocused("S3E5")
    }

    @Test
    fun `Waits for a season to load before going to its episodes`() {
        show()
        press(Key.DirectionUp, Key.DirectionLeft)
        assertFocused("Season 2")
        press(Key.DirectionDown)
        assertFocused("Season 2")
        finishLoading(10, 6)
        assertFocused("S2E7")
    }

    @Test
    fun `Choosing a season goes to its episodes`() {
        show()
        press(Key.DirectionUp, Key.DirectionRight)
        assertFocused("Season 4")
        finishLoading(6, 0)
        picture("upcoming")
        press(Key.DirectionCenter)
        assertFocused("S4E1")
    }

    @Test
    fun `Goes to the cast and back`() {
        show()
        press(Key.DirectionUp, Key.DirectionRight, Key.DirectionRight)
        assertFocused("Cast")
        assertEquals("Season 3 is still showing", 2, position.seasonTabIndex)
        press(Key.DirectionCenter)
        rule.onNode(isFocused() and hasAnySibling(hasText("Person 1"))).assertIsDisplayed()
        picture("cast")
        press(Key.DirectionDown)
        rule.onNode(isFocused() and hasAnySibling(hasText("Similar 1"))).assertIsDisplayed()
        picture("similar")
        press(Key.DirectionUp, Key.DirectionUp)
        assertFocused("S3E")
        rule.onNode(hasText("Lanternfall")).assertIsDisplayed()
    }
}
