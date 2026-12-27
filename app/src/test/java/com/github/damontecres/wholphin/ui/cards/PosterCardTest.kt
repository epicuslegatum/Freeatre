package com.github.damontecres.wholphin.ui.cards

import androidx.compose.ui.graphics.Color
import com.github.damontecres.wholphin.data.model.CardArtwork
import com.github.damontecres.wholphin.data.model.CardArtworkPart
import com.github.damontecres.wholphin.data.model.CardArtworks
import com.github.damontecres.wholphin.data.model.CardLook
import com.github.damontecres.wholphin.data.model.CardPictureType
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class PosterCardTest {
    @Test
    fun `Reads what the companion sends`() {
        val json = Json { ignoreUnknownKeys = true }
        val look = json.decodeFromString<CardLook>("""{"columns": 12, "picture": "backdrop", "border": "#ffffff", "newer": 1}""")
        assertEquals(CardLook(columns = 12, picture = CardPictureType.BACKDROP, border = "#ffffff"), look)
        assertEquals(CardLook(), CardLook().coerced())
        assertEquals(3, CardLook(columns = 0).coerced().columns)
    }

    @Test
    fun `Fades before the picture ends`() {
        val look = CardLook()
        assertEquals(.4f to .88f, look.fadeRange(true))
        val (start, end) = look.fadeRange(false)
        assertEquals(150f / 169, end, .001f)
        assertEquals(end - .2f, start, .001f)
        // Never the wrong way around
        for (height in listOf(100, 166, 250)) {
            for (from in listOf(0, 50, 99)) {
                for (to in listOf(1, 60, 100)) {
                    val (a, b) = look.copy(height = height, fadeStart = from, fadeEnd = to).fadeRange(true)
                    assertTrue("$height $from $to", a in 0f..1f && b in 0f..1f && a < b)
                }
            }
        }
    }

    @Test
    fun `Framing never leaves a gap`() {
        // The same as filling the space
        assertEquals(
            FramedPicture(1f, 1.5f, 0f, 0f),
            framePicture(CardArtworkPart(ratio = 2 / 3f)).let { it.copy(height = 1.5f, top = 0f) },
        )
        val wide = framePicture(CardArtworkPart(ratio = 16 / 9f))
        assertEquals(1.5f, wide.height, .001f)
        assertEquals((1 - wide.width) / 2, wide.left, .001f)
        for (ratio in listOf(.1f, .5f, 2 / 3f, 1f, 1.78f, 10f)) {
            for (zoom in listOf(0f, .5f, 1f, 3f, 99f)) {
                for (move in listOf(-9f, -.2f, 0f, .2f, 9f)) {
                    val framed = framePicture(CardArtworkPart(ratio = ratio, x = move, y = move, zoom = zoom))
                    val about = "$ratio $zoom $move"
                    assertTrue(about, framed.left <= 0f && framed.left + framed.width >= .999f)
                    assertTrue(about, framed.top <= 0f && framed.bottom >= .899f)
                    val (start, end) = CardLook().fadeRange(true, framed.bottom)
                    assertTrue(about, start < end && end <= framed.bottom / 1.69f + .001f)
                }
            }
        }
    }

    @Test
    fun `Picks the right picture`() {
        val found = CardArtwork(CardArtworkPart("a.jpg"), CardArtworkPart("b.png"))
        val chosen = found.copy(chosen = listOf("p"))

        fun pick(
            type: CardPictureType,
            artwork: CardArtwork?,
        ) = choosePictures(type, artwork, { it.file }, { it.name }).map { it.url to it.hasTitle }

        val poster = "PRIMARY" to true
        assertEquals(listOf("a.jpg" to false, poster), pick(CardPictureType.CLEAN, found))
        assertEquals(listOf(poster), pick(CardPictureType.CLEAN, null))
        assertEquals(listOf("BACKDROP" to false, poster), pick(CardPictureType.BACKDROP, found))
        assertEquals(listOf(poster), pick(CardPictureType.POSTER, found))
        assertEquals(listOf("a.jpg" to false, poster), pick(CardPictureType.POSTER, chosen))
    }

    @Test
    fun `Fades into a colour that goes with the picture that's used`() {
        val artwork = CardArtwork(CardArtworkPart("a.jpg", colour = "#102030"), colours = mapOf("Primary" to "#302010"))

        fun colours(
            type: CardPictureType,
            artwork: CardArtwork?,
        ) = choosePictures(type, artwork, { it.file }, { it.name }).map { it.colour }

        assertEquals(listOf("#102030", "#302010"), colours(CardPictureType.CLEAN, artwork))
        assertEquals(listOf(null, "#302010"), colours(CardPictureType.BACKDROP, artwork))
        assertEquals(listOf(null), colours(CardPictureType.CLEAN, null))
        assertEquals(Color(0xFF102030), parseColor("#102030", Color.Black))
        for (bad in listOf(null, "", "#12", "#gggggg")) assertEquals(Color.Red, parseColor(bad, Color.Red))
    }

    @Test
    fun `Reads the companion's artwork`() {
        val json = """{"p": {"file": "a.jpg", "ratio": 0.667, "x": 0.1, "zoom": 2}, "t": {"use": "words", "x": 0}, "c": ["p", "t"]}"""
        val artwork = Json.decodeFromString<CardArtwork>(json)
        assertTrue(artwork.pictureChosen && artwork.titleChosen)
        assertEquals(CardArtworkPart("a.jpg", .667f, null, .1f, 0f, 2f), artwork.picture)
        val all = CardArtworks("http://x/", mapOf(UUID(0, 1) to artwork))
        assertEquals(all, Json.decodeFromString<CardArtworks>(Json.encodeToString(all)))
        assertEquals("http://x/a.jpg", all.url(artwork.picture!!, 200))
        assertEquals("http://x/a.jpg/208", all.copy(sized = true).url(artwork.picture!!, 200))
        assertEquals(null, all.url(artwork.title!!, 200))
    }

    @Test
    fun `Wide titles aren't much bigger than square ones`() {
        val look = CardLook()
        val area = listOf(1.4f, 2f, 3f).map { look.titleWidth(it) * look.titleWidth(it) / it }
        assertTrue(area.max() / area.min() < 1.6f)
        assertEquals(1.04f, look.titleWidth(10f), .001f)
        assertEquals(.18f, look.titleWidth(.5f), .001f)
    }

    @Test
    fun `Titles at the ends of a row have room to grow`() {
        for (grow in listOf(0, 55, 200)) {
            val look = CardLook(titleGrow = grow)
            for (ratio in listOf(.5f, 2f, 4f, 10f)) {
                assertTrue(look.titleWidth(ratio) * (1 + grow / 100f) <= 1 + look.overhang * 2)
            }
        }
        assertTrue(CardLook(picture = CardPictureType.POSTER).overhang < .1f)
    }

    @Test
    fun `Only fades the titles beside it`() {
        assertEquals(listOf(9, 11), (0..30).filter { isBeside(it, 10, 8) })
        // Not at the other end of the row before or after
        assertEquals(listOf(9), (0..30).filter { isBeside(it, 8, 8) })
        assertEquals(listOf(6), (0..30).filter { isBeside(it, 7, 8) })
        assertEquals(emptyList<Int>(), (0..30).filter { isBeside(it, -1, 8) })
    }

    @Test
    fun `Asks for images as big as they'll be`() {
        val look = CardLook()
        assertTrue(look.picturePixels(200, null) in 216..217)
        assertTrue(look.titlePixels(200, 10f) in 322..324)
        val artworks =
            CardArtworks(
                "",
                mapOf(
                    UUID(0, 1) to CardArtwork(CardArtworkPart("a.jpg", 2 / 3f), CardArtworkPart("b.png", 10f)),
                    UUID(0, 2) to CardArtwork(null, CardArtworkPart("c.png", 2f)),
                ),
                sized = true,
            )
        assertEquals(listOf("a.jpg/224", "b.png/336"), artworks.allUrls(look, 200))
    }
}
