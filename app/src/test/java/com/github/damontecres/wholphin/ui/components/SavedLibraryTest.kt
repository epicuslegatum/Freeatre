package com.github.damontecres.wholphin.ui.components

import android.widget.Toast
import androidx.lifecycle.SavedStateHandle
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.CollectionFolderFilter
import com.github.damontecres.wholphin.data.model.GetItemsFilter
import com.github.damontecres.wholphin.data.model.WantedItem
import com.github.damontecres.wholphin.data.model.WantedKind
import com.github.damontecres.wholphin.data.model.WantedStatus
import com.github.damontecres.wholphin.services.CachedPage
import com.github.damontecres.wholphin.services.CachedRow
import com.github.damontecres.wholphin.services.CompanionService
import com.github.damontecres.wholphin.services.DeletedItem
import com.github.damontecres.wholphin.services.MediaManagementService
import com.github.damontecres.wholphin.services.PageCache
import com.github.damontecres.wholphin.ui.successQueryResult
import com.github.damontecres.wholphin.ui.successResponse
import com.github.damontecres.wholphin.util.DataLoadingState
import com.github.damontecres.wholphin.util.GetItemsRequestHandler
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.configure
import com.github.damontecres.wholphin.util.reset
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.operations.LibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.UUID

/**
 * Libraries open with what they had last time, and don't wait for the companion
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedLibraryTest {
    private val testDispatcher = StandardTestDispatcher()
    private val api = mockk<ApiClient>(relaxed = true)
    private val library = BaseItemDto(id = UUID(0, 1), type = BaseItemKind.COLLECTION_FOLDER, collectionType = CollectionType.MOVIES)
    private val pageCache = mockk<PageCache>(relaxed = true)
    private val companion = mockk<CompanionService>(relaxed = true)
    private val server = CompletableDeferred<Unit>()

    private fun films(vararg names: String) = names.map { BaseItemDto(id = UUID.randomUUID(), type = BaseItemKind.MOVIE, name = it) }

    private fun wanted(
        n: Long,
        title: String,
        before: Int,
    ) = WantedItem(id = UUID(1, n).toString(), kind = WantedKind.FILM, title = title, status = WantedStatus.MISSING, before = before)

    @Before
    fun setUp() {
        WholphinDispatchers.configure(testDispatcher)
        val libraryApi = mockk<LibraryApi>()
        every { api.libraryApi } returns libraryApi
        coEvery { libraryApi.getItem(any<UUID>()) } returns successResponse(library)
        every { pageCache.key(any(), *anyVararg()) } returns "key"
        coEvery { pageCache.getPage("key") } returns null
        coEvery { companion.getLastForLibrary(any()) } returns null
        coEvery { companion.getForLibrary(any()) } returns null
        mockkStatic(Toast::class)
        every { Toast.makeText(any(), any<CharSequence>(), any()) } returns mockk(relaxed = true)
        mockkObject(GetItemsRequestHandler)
        coEvery { GetItemsRequestHandler.execute(api, any()) } coAnswers {
            server.await()
            successQueryResult(films("A", "B", "C", "D"))
        }
    }

    @After
    fun tearDown() {
        WholphinDispatchers.reset()
        unmockkObject(GetItemsRequestHandler)
        unmockkStatic(Toast::class)
    }

    private fun open(): CollectionFolderViewModel {
        val serverRepository = mockk<ServerRepository>(relaxed = true) { every { currentUser } returns null }
        val mediaManagementService =
            mockk<MediaManagementService>(relaxed = true) { every { deletedItemFlow } returns MutableSharedFlow<DeletedItem>() }
        return CollectionFolderViewModel(
            savedStateHandle = SavedStateHandle(),
            api = api,
            context = mockk(relaxed = true),
            serverRepository = serverRepository,
            libraryDisplayInfoDao = mockk(relaxed = true),
            favoriteWatchManager = mockk(relaxed = true),
            backdropService = mockk(relaxed = true),
            navigationManager = mockk(relaxed = true),
            themeSongPlayer = mockk(relaxed = true),
            userPreferencesService = mockk(relaxed = true),
            mediaManagementService = mediaManagementService,
            musicService = mockk(relaxed = true),
            streamChoiceService = mockk(relaxed = true),
            serverReportService = mockk(relaxed = true),
            filterOptionCache = mockk(relaxed = true),
            companionService = companion,
            pageCache = pageCache,
            imagePreloader = mockk(relaxed = true),
            cardLookService = mockk(relaxed = true),
            itemId = library.id.toString(),
            initialSortAndDirection = null,
            recursive = true,
            collectionFilter = CollectionFolderFilter(filter = GetItemsFilter(includeItemTypes = listOf(BaseItemKind.MOVIE))),
            useSeriesForPrimary = true,
            defaultViewOptions = ViewOptionsPoster,
        )
    }

    private val CollectionFolderViewModel.names
        get() = (state.value.items as? DataLoadingState.Success<List<BaseItem?>>)?.data?.map { it?.name }

    @Test
    fun `Opens with what was saved, then updates`() =
        runTest(testDispatcher) {
            coEvery { pageCache.getPage("key") } returns CachedPage(listOf(CachedRow(films("A", "C"))), library)
            val viewModel = open()
            advanceUntilIdle()
            assertEquals(listOf("A", "C"), viewModel.names)

            server.complete(Unit)
            advanceUntilIdle()
            assertEquals(listOf("A", "B", "C", "D"), viewModel.names)
            coVerify {
                pageCache.putPage(
                    "key",
                    match { page ->
                        page.rows
                            .single()
                            .items.size == 4 && page.parent == library
                    },
                )
            }
        }

    @Test
    fun `Keeps what was saved if the server can't be reached`() =
        runTest(testDispatcher) {
            coEvery { pageCache.getPage("key") } returns CachedPage(listOf(CachedRow(films("A", "C"))), library)
            coEvery { GetItemsRequestHandler.execute(api, any()) } throws IOException()
            val viewModel = open()
            advanceUntilIdle()
            assertEquals(listOf("A", "C"), viewModel.names)
        }

    @Test
    fun `Shows an error if there's nothing saved`() =
        runTest(testDispatcher) {
            coEvery { GetItemsRequestHandler.execute(api, any()) } throws IOException()
            val viewModel = open()
            advanceUntilIdle()
            assertTrue(viewModel.state.value.items is DataLoadingState.Error)
        }

    @Test
    fun `Adds wanted items later without moving the focused one`() =
        runTest(testDispatcher) {
            val answer = CompletableDeferred<List<WantedItem>>()
            coEvery { companion.getForLibrary(library.id) } coAnswers { answer.await() }
            server.complete(Unit)
            val viewModel = open()
            advanceUntilIdle()
            assertEquals(listOf("A", "B", "C", "D"), viewModel.names)

            viewModel.position = 1
            answer.complete(listOf(wanted(1, "before", 1), wanted(2, "after", 3)))
            advanceUntilIdle()
            assertEquals(listOf("A", "B", "C", "after", "D"), viewModel.names)
        }

    @Test
    fun `Starts with last time's wanted items`() =
        runTest(testDispatcher) {
            coEvery { companion.getLastForLibrary(library.id) } returns listOf(wanted(1, "early", 0))
            server.complete(Unit)
            val viewModel = open()
            advanceUntilIdle()
            assertEquals(listOf("early", "A", "B", "C", "D"), viewModel.names)
        }
}
