package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.model.BaseItem
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class HiddenItemsTest {
    private val film = "00000000000000000000000000000aaa"
    private val show = "00000000000000000000000000000bbb"
    private val hidden = mapOf(film to "Movie", show to "Series")
    private val asked = mutableListOf<String>()

    private fun get(
        path: String,
        answer: String,
        hidden: () -> Map<String, String> = { this.hidden },
    ): String =
        OkHttpClient
            .Builder()
            .addInterceptor(HiddenInterceptor(hidden))
            .addInterceptor { chain ->
                asked += chain.request().url.toString()
                Response
                    .Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(answer.toResponseBody())
                    .build()
            }.build()
            .newCall(Request.Builder().url("http://tv/jellyfin/$path").build())
            .execute()
            .body
            .string()

    @Test
    fun `Only changes lists`() {
        for (path in listOf("Items", "Items/Latest", "UserItems/Resume", "Shows/NextUp", "Items/$film/Similar", "jellyfin/Items")) {
            assertTrue(path, isList("http://tv/$path".toHttpUrl()))
        }
        for (path in listOf("Items/$film", "Playlists/$film/Items", "Shows/$show/Episodes", "Users/Me", "Items/$film/Images/Primary", "")) {
            assertFalse(path, isList("http://tv/$path".toHttpUrl()))
        }
    }

    @Test
    fun `Asks the server to leave them out`() {
        get("Items?includeItemTypes=Movie&limit=5", "{}")
        get("Items?excludeItemIds=1&excludeItemIds=2,3", "{}")
        get("Items?includeItemTypes=Episode", "{}")
        assertEquals(
            listOf(
                "http://tv/jellyfin/Items?includeItemTypes=Movie&limit=5&excludeItemIds=$film",
                "http://tv/jellyfin/Items?excludeItemIds=1,2,3,$film,$show",
                "http://tv/jellyfin/Items?includeItemTypes=Episode",
            ),
            asked,
        )
    }

    @Test
    fun `Keeps addresses short enough`() {
        val many = (1..2000).associate { UUID(0, it.toLong()).toHiddenId() to "Movie" }
        val length = excludeHidden("http://tv/Items?a=${"b".repeat(500)}".toHttpUrl(), many).toString().length
        assertTrue("$length", length in 7000..8000)
        val long = "http://tv/Items?a=${"b".repeat(9000)}".toHttpUrl()
        assertEquals(long, excludeHidden(long, many))
    }

    @Test
    fun `Leaves out episodes of hidden shows`() {
        val answer = """{"Items":[{"Id":"1","SeriesId":"$show"},{"Id":"2","SeriesId":null},{"Id":"$film"}],"TotalRecordCount":3}"""
        val expected = """{"Items":[{"Id":"2","SeriesId":null}],"TotalRecordCount":1}"""
        assertEquals(expected, get("Shows/NextUp", answer))
        // More pages still depend on the total
        assertTrue(get("Shows/NextUp", answer.replace(":3}", ":300}")).contains(""""TotalRecordCount":300"""))
        assertEquals("""[{"Id":"2"}]""", get("Items/Latest", """[{"Id":"2"},{"Id":"$film"}]"""))
        assertEquals("""{"Items":[]}""", get("Items?ids=$film", """{"Items":[{"Id":"$film"}]}"""))
    }

    @Test
    fun `Finds ids anywhere in some text`() {
        for (found in listOf(
            film,
            "\"$film\"",
            "{\"Id\":\"${film.uppercase()}\"}",
            "x$show",
        )) {
            assertTrue(found, mentions(found, hidden.keys))
        }
        for (other in listOf(
            "",
            "\"${film.drop(1)}\"",
            "\"0$film\"",
            "a b c",
            "\"${"0".repeat(32)}\"",
        )) {
            assertFalse(other, mentions(other, hidden.keys))
        }
    }

    @Test
    fun `Shows what's inside a hidden item`() {
        val answer = """{"Items":[{"Id":"1","SeriesId":"$show"}]}"""
        val dashed = "00000000-0000-0000-0000-000000000bbb"
        assertEquals(answer, get("Items?parentId=$dashed", answer))
        assertEquals(answer, get("Shows/NextUp?seriesId=$dashed", answer))
        assertEquals("http://tv/jellyfin/Items?parentId=$dashed", asked.first())
    }

    @Test
    fun `Doesn't touch anything else`() {
        assertEquals("not json $film", get("Items", "not json $film"))
        assertEquals("""{ "Items": [] }""", get("Items", """{ "Items": [] }"""))
        assertEquals("[ ]", get("Items/Latest", "[ ]", hidden = { emptyMap() }))
        // Would otherwise wait for itself
        get("Items?tags=hidden", "{}", hidden = { error("Not needed") })
        get("Users/Me", "{}", hidden = { error("Not needed") })
    }

    @Test
    fun `Hides the whole show from an episode`() {
        fun item(
            id: Long,
            type: BaseItemKind,
            series: Long? = null,
        ) = BaseItem(BaseItemDto(id = UUID(0, id), type = type, seriesId = series?.let { UUID(0, it) }), false)
        val episode = item(1, BaseItemKind.EPISODE, 9)
        val others = listOf(null, episode, item(2, BaseItemKind.EPISODE, 9), item(9, BaseItemKind.SERIES), item(3, BaseItemKind.MOVIE))
        assertEquals(UUID(0, 9), episode.hideableId)
        assertEquals(listOf(null, UUID(0, 3)), others.withoutHidden(episode).map { it?.id })
        assertEquals(null, item(4, BaseItemKind.PERSON).hideableId)
    }
}
