package com.github.damontecres.wholphin.ui.cards

import com.github.damontecres.wholphin.data.model.CardArt
import com.github.damontecres.wholphin.data.model.CardLook
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PosterCardTest {
    @Test
    fun `Reads what the companion sends`() {
        val json = Json { ignoreUnknownKeys = true }
        val look = json.decodeFromString<CardLook>("""{"columns": 12, "art": "backdrop", "border": "#ffffff", "newer": 1}""")
        assertEquals(CardLook(columns = 12, art = CardArt.BACKDROP, border = "#ffffff"), look)
        assertEquals(CardLook(), CardLook().coerced())
        assertEquals(3, CardLook(columns = 0).coerced().columns)
    }

    @Test
    fun `Fades before the picture ends`() {
        val look = CardLook()
        assertEquals(.4f to .7f, look.fadeRange(true))
        val (start, end) = look.fadeRange(false)
        assertEquals(150f / 166, end, .001f)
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
    fun `Wide titles aren't much bigger than square ones`() {
        val look = CardLook()
        val area = listOf(1.4f, 2f, 3f).map { look.titleWidth(it) * look.titleWidth(it) / it }
        assertTrue(area.max() / area.min() < 1.6f)
        assertEquals(1.04f, look.titleWidth(10f), .001f)
        assertEquals(.18f, look.titleWidth(.5f), .001f)
    }
}
