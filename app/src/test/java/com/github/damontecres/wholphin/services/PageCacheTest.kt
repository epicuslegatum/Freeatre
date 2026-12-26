package com.github.damontecres.wholphin.services

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.JellyfinUser
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.util.UUID

@Config(application = Application::class, sdk = [34])
@RunWith(RobolectricTestRunner::class)
class PageCacheTest {
    private fun cacheFor(user: UUID?): PageCache {
        val jellyfinUser =
            user?.let {
                mockk<JellyfinUser> {
                    every { id } returns it
                    every { serverId } returns UUID(0, 9)
                }
            }
        return PageCache(
            ApplicationProvider.getApplicationContext(),
            mockk<ServerRepository> { every { currentUser } returns jellyfinUser },
        )
    }

    private val page =
        CachedPage(
            rows =
                listOf(
                    CachedRow(
                        listOf(
                            BaseItemDto(
                                id = UUID(0, 5),
                                type = BaseItemKind.MOVIE,
                                name = "Film",
                                premiereDate = LocalDateTime.of(2026, 1, 2, 3, 4),
                            ),
                        ),
                        total = 100,
                    ),
                ),
            parent = BaseItemDto(id = UUID(0, 6), type = BaseItemKind.COLLECTION_FOLDER),
        )

    @Test
    fun `Lasts after the app closes`() =
        runBlocking {
            val cache = cacheFor(UUID(0, 1))
            val key = cache.key("library", "a")!!
            cache.putPage(key, page)
            assertEquals(page, cacheFor(UUID(0, 1)).getPage(key))

            cache.removeAll("wanted")
            assertEquals(page, cache.getPage(key))
            cache.removeAll("library")
            assertNull(cache.getPage(key))
            assertNull(cacheFor(UUID(0, 1)).getPage(key))
        }

    @Test
    fun `Ignores what it can't read`() =
        runBlocking {
            val cache = cacheFor(UUID(0, 1))
            cache.putText("library-x", "{\"rows\": 3}")
            assertNull(cache.getPage("library-x"))
            assertNull(cache.getText("library-x"))
        }

    @Test
    fun `Users don't share`() {
        assertNotEquals(cacheFor(UUID(0, 1)).key("library", "a"), cacheFor(UUID(0, 2)).key("library", "a"))
        assertNull(cacheFor(null).key("library", "a"))
    }
}
