package com.github.damontecres.wholphin.data

import com.github.damontecres.wholphin.data.model.GrabState
import com.github.damontecres.wholphin.data.model.GrabStatus
import com.github.damontecres.wholphin.data.model.WantedItem
import com.github.damontecres.wholphin.data.model.WantedKind
import com.github.damontecres.wholphin.data.model.WantedStatus
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WantedItemTest {
    private val episode =
        WantedItem(
            id = "a",
            kind = WantedKind.EPISODE,
            title = "Pilot",
            status = WantedStatus.MISSING,
            season = 2,
            episode = 3,
            source = "episode/5/123",
        )

    @Test
    fun `Episodes know what their season is called`() {
        assertEquals("season/5/2", episode.seasonSource)
        assertNull(episode.copy(source = null).seasonSource)
        assertNull(episode.copy(kind = WantedKind.SEASON, source = "season/5/2").seasonSource)
        assertNull(episode.copy(kind = WantedKind.FILM, source = "film/5", season = null).seasonSource)
    }

    @Test
    fun `Items from before downloading was possible still work`() {
        val old = """{"id":"a","kind":"film","title":"Nine","status":"missing"}"""
        assertNull(Json.decodeFromString<WantedItem>(old).source)
    }

    @Test
    fun `Every state that the companion sends is understood`() {
        listOf("idle", "searching", "starting", "downloading", "importing", "stuck", "nothing", "failed", "done").forEach {
            val status = Json.decodeFromString<GrabStatus>("""{"allowed":true,"state":"$it"}""")
            assertEquals(GrabState.valueOf(it.uppercase()), status.state)
        }
    }
}
