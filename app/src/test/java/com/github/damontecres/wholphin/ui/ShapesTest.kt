package com.github.damontecres.wholphin.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.AsyncImagePreviewHandler
import coil3.compose.LocalAsyncImagePreviewHandler
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.CardArtwork
import com.github.damontecres.wholphin.data.model.CardArtworkPart
import com.github.damontecres.wholphin.data.model.CardArtworks
import com.github.damontecres.wholphin.data.model.CardLook
import com.github.damontecres.wholphin.data.model.CardPictureType
import com.github.damontecres.wholphin.data.model.WantedItem
import com.github.damontecres.wholphin.data.model.WantedKind
import com.github.damontecres.wholphin.data.model.WantedStatus
import com.github.damontecres.wholphin.ui.cards.LocalCardArtworks
import com.github.damontecres.wholphin.ui.cards.PosterCard
import com.github.damontecres.wholphin.ui.theme.WholphinTheme
import io.mockk.every
import io.mockk.mockk
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.jellyfin.sdk.model.api.UserItemDataDto
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.github.damontecres.wholphin.ui.cards.LocalPosterGrid
import com.github.damontecres.wholphin.ui.cards.PosterGrid
import com.github.damontecres.wholphin.ui.cards.overhang
import com.github.damontecres.wholphin.ui.detail.CardGrid
import java.io.File
import java.util.UUID

@OptIn(ExperimentalCoilApi::class, androidx.compose.ui.test.ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@RunWith(RobolectricTestRunner::class)
class ShapesTest {
    @get:Rule
    val rule = createComposeRule()

    private val titles = listOf("Harbour Lights", "Nine", "The Long Quiet Road Home", "Ember", "Glasshouse", "Marrow", "Orbit")
    private val colours = listOf(0xFFE07A3F, 0xFF3F8FE0, 0xFFE8D9A0, 0xFF2F9E6E, 0xFFB23A48, 0xFF7A5CC0)

    private fun item(n: Int): BaseItem {
        val id = UUID(0, n.toLong() + 1)
        if (n % 6 == 3) {
            return WantedItem(
                id = id.toString(),
                kind = WantedKind.FILM,
                title = titles[n % 7],
                status = WantedStatus.entries[n / 6 % 4],
                date = "2099-03-03",
                year = 2027,
                backdrop = "b$n",
                poster = "p$n",
            ).toBaseItem()
        }
        return BaseItem(
            BaseItemDto(
                id = id,
                type = BaseItemKind.SERIES,
                name = titles[n % 7],
                productionYear = 2000 + n,
                imageTags = if (n % 5 == 4) mapOf() else mapOf(ImageType.LOGO to "x"),
                userData =
                    UserItemDataDto(
                        unplayedItemCount = if (n % 3 == 0) 12 else null,
                        playbackPositionTicks = 0,
                        playCount = 0,
                        playedPercentage = if (n == 2) 40.0 else null,
                        isFavorite = n == 1,
                        played = n % 4 == 1,
                        key = "a",
                        itemId = id,
                    ),
            ),
        )
    }

    /** A wide picture with a white circle at the right, to frame */
    private fun wide(): coil3.Image {
        val bitmap = Bitmap.createBitmap(1600, 900, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(0xFF3355AA.toInt())
        android.graphics.Canvas(bitmap).drawCircle(1250f, 350f, 200f, android.graphics.Paint().apply { color = -1 })
        return bitmap.asImage()
    }

    private fun picture(url: String): coil3.Image {
        if (url.endsWith("w.jpg")) return wide()
        val n = url.drop(1).substringBefore('/').hashCode()
        val logo = url.startsWith("l")
        val (w, h) = if (logo) listOf(300 to 100, 200 to 140, 260 to 60)[n.mod(3)] else 200 to 300
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        // One in five titles is black, which should turn white
        bitmap.eraseColor(if (logo && n % 5 == 0) 0xFF000000.toInt() else colours[(n + if (logo) 2 else 0).mod(6)].toInt())
        return bitmap.asImage()
    }

    @Test
    fun cards() {
        var look by mutableStateOf(CardLook())
        var grid by mutableStateOf(PosterGrid())
        val focus = FocusRequester()
        var top = 0f
        rule.setContent {
            WholphinTheme {
                CompositionLocalProvider(
                    LocalInspectionMode provides true,
                    LocalPosterGrid provides grid,
                    LocalCardArtworks provides
                        CardArtworks(
                            "",
                            (0..200).associate { n ->
                                UUID(0, n + 1L) to
                                    if (n % 9 == 1) CardArtwork() else CardArtwork(CardArtworkPart("b$n", 2 / 3f, colour = listOf("#4a2a12", "#0f3050", "#3a3520", "#0f3a26", "#4a1016", "#2a1c50")[n % 6]), CardArtworkPart("l$n", 3f))
                            },
                        ),
                    LocalAsyncImagePreviewHandler provides AsyncImagePreviewHandler { picture(it.data.toString()) },
                    LocalImageUrlService provides
                        mockk(relaxed = true) {
                            every { getItemImageUrl(any<BaseItem>(), any(), any(), any(), any()) } answers {
                                val item = firstArg<BaseItem>()
                                if (item.wanted != null && secondArg<ImageType>() == ImageType.LOGO) {
                                    null
                                } else {
                                    secondArg<ImageType>().name.take(1).lowercase() + item.id.leastSignificantBits
                                }
                            }
                        },
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                            .padding(start = 64.dp, end = 24.dp, top = 90.dp),
                    ) {
                        val items = remember { List(60) { item(it) } }
                        CardGrid(
                            pager = items,
                            onClickItem = { _, _ -> },
                            onLongClickItem = { _, _ -> },
                            onClickPlay = { _, _ -> },
                            letterPosition = { 0 },
                            gridFocusRequester = focus,
                            showJumpButtons = false,
                            showLetterButtons = true,
                            columns = look.columns,
                            spacing = (look.spacing / 2f).dp,
                            overhang = look.overhang,
                            cardContent = { details ->
                                PosterCard(
                                    item = details.item,
                                    look = look,
                                    widthPx = details.widthPx,
                                    onClick = details.onClick,
                                    onLongClick = details.onLongClick,
                                    index = details.index,
                                    modifier =
                                        details.mod.then(
                                            if (details.index == 17) Modifier.onGloballyPositioned { top = it.positionInRoot().y } else Modifier,
                                        ),
                                )
                            },
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
        rule.runOnIdle { focus.requestFocus() }

        fun press(key: Key) {
            rule.onRoot().performKeyInput { pressKey(key) }
        }

        fun save(name: String) {
            rule.mainClock.advanceTimeBy(1000)
            rule.waitForIdle()
            File("build/screenshots").mkdirs()
            File("build/screenshots/$name.jpg").outputStream().use {
                rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.JPEG, 92, it)
            }
        }
        save("aleft")
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        save("bmiddle")
        repeat(4) { press(Key.DirectionRight) }
        save("cright")
        // Moving down scrolls, but moving across afterwards shouldn't
        repeat(2) { press(Key.DirectionDown) }
        rule.mainClock.advanceTimeBy(2000)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        val seen = mutableListOf(top)
        repeat(3) {
            press(Key.DirectionLeft)
            repeat(30) {
                rule.mainClock.advanceTimeByFrame()
                seen += top
            }
        }
        println("TOPS ${seen.distinct()}")
        rule.mainClock.autoAdvance = true
        save("dscrolled")
        org.junit.Assert.assertEquals("${seen.distinct()}", 1, seen.distinct().size)
        look = CardLook(columns = 12, spacing = 16)
        save("etwelve")
    }

    @Test
    fun halo() {
        val bitmap = Bitmap.createBitmap(400, 100, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bitmap).drawRect(100f, 20f, 300f, 80f, android.graphics.Paint().apply { color = -1 })
        val start = System.nanoTime()
        val halo = com.github.damontecres.wholphin.ui.cards.createHalo(bitmap).asAndroidBitmap()
        println("HALO ${halo.width}x${halo.height} ${(System.nanoTime() - start) / 1000}us")
        org.junit.Assert.assertTrue(halo.getPixel(halo.width / 2, halo.height / 2) ushr 24 > 200)
        org.junit.Assert.assertEquals(0, halo.getPixel(0, 0) ushr 24)
    }

    @Test
    fun wanted() {
        val e = WantedItem(id = "x", kind = WantedKind.EPISODE, title = "The Lighthouse", status = WantedStatus.MISSING, date = "2024-03-03", show = "Harbour Lights", season = 2, episode = 4, source = "episode/5/9", overview = "A storm cuts the island off, and Mara finds a letter that was never meant to be read.")
        var status by mutableStateOf<com.github.damontecres.wholphin.data.model.GrabStatus?>(null)
        var season by mutableStateOf(false)
        rule.setContent {
            WholphinTheme {
                Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF35506B))) {
                    com.github.damontecres.wholphin.ui.detail.WantedContent(e, status, season, {}, {})
                }
            }
        }
        fun save(name: String) {
            rule.mainClock.advanceTimeBy(1500)
            rule.waitForIdle()
            val b = rule.onRoot().captureToImage().asAndroidBitmap()
            File("build/screenshots").mkdirs()
            File("build/screenshots/$name.jpg").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        }
        val S = com.github.damontecres.wholphin.data.model.GrabState.IDLE
        status = com.github.damontecres.wholphin.data.model.GrabStatus(true, S); save("want1")
        status = com.github.damontecres.wholphin.data.model.GrabStatus(true, com.github.damontecres.wholphin.data.model.GrabState.DOWNLOADING, 45, 12); save("want2")
        season = true
        status = com.github.damontecres.wholphin.data.model.GrabStatus(true, com.github.damontecres.wholphin.data.model.GrabState.NOTHING); save("want3")
    }

    @Test
    fun mist() {
        var clock = 0L
        val ambience = com.github.damontecres.wholphin.ui.ambience.Ambience { clock }
        var level by mutableStateOf(.35f)
        rule.setContent {
            WholphinTheme {
                Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0xFF14121A))) {
                    com.github.damontecres.wholphin.ui.ambience.Mist(level, .5f, androidx.compose.ui.graphics.Color(0xFF4F6F9A) to androidx.compose.ui.graphics.Color(0xFF6A4579), ambience)
                }
            }
        }
        repeat(20) { rule.waitForIdle(); Thread.sleep(50) }
        for (n in 1..3) {
            if (n == 3) level = .8f
            rule.mainClock.advanceTimeBy(2500)
            rule.waitForIdle()
            val b = rule.onRoot().captureToImage().asAndroidBitmap()
            File("build/screenshots").mkdirs()
            File("build/screenshots/mist$n.jpg").outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            repeat(300) { clock += 100; ambience.pace = 2f; ambience.advance(.1) }
        }
    }
}
