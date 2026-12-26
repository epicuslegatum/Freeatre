package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.BaseItem
import com.github.damontecres.wholphin.data.model.JellyfinUser
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.exception.ApiClientException
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemFields
import org.jellyfin.sdk.model.api.request.GetItemsRequest
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

/**
 * Hides films, shows and collections, using the companion. [HiddenItems] is what keeps them out of sight.
 */
@Singleton
class HiddenService
    @Inject
    constructor(
        private val api: ApiClient,
        private val serverRepository: ServerRepository,
        private val companionService: CompanionService,
        private val hiddenItems: HiddenItems,
        private val pageCache: PageCache,
        private val mediaManagementService: MediaManagementService,
    ) {
        private val json = Json { ignoreUnknownKeys = true }

        private val _pin = MutableStateFlow(HiddenPin.UNKNOWN)
        val pin: StateFlow<HiddenPin> = _pin.asStateFlow()

        /**
         * Keep up with changes made elsewhere until cancelled
         */
        suspend fun follow() {
            serverRepository.current
                .map { it?.user }
                .distinctUntilChanged { old, new -> old?.id == new?.id }
                .collectLatest { user ->
                    _pin.value = HiddenPin.UNKNOWN
                    while (user != null) {
                        refresh(user)
                        delay(60.seconds)
                    }
                }
        }

        private suspend fun refresh(user: JellyfinUser) {
            val answer = companionService.getHidden()
            val items =
                if (answer != null) {
                    try {
                        val hidden = json.decodeFromString<HiddenResponse>(answer)
                        _pin.value =
                            when {
                                hidden.pin -> HiddenPin.SET
                                hidden.admin -> HiddenPin.CAN_CREATE
                                else -> HiddenPin.MISSING
                            }
                        hidden.items
                    } catch (ex: IllegalArgumentException) {
                        Timber.w(ex, "Unexpected hidden items")
                        null
                    }
                } else if (!hiddenItems.isKnown(user.id)) {
                    // Without the companion, there can still be tags
                    getTagged(user)
                } else {
                    null
                }
            if (serverRepository.currentUser?.id != user.id) return
            if (items == null) {
                hiddenItems.giveUp(user.id)
            } else if (hiddenItems.set(user.id, items)) {
                pageCache.clear()
            }
        }

        private suspend fun getTagged(user: JellyfinUser): Map<String, String>? {
            val tags = listOf(TAG, "$TAG-${user.name?.trim()?.lowercase()}")
            return try {
                api.libraryApi
                    .getItems(
                        GetItemsRequest(
                            userId = user.id,
                            recursive = true,
                            includeItemTypes = HIDEABLE_TYPES,
                            tags = tags,
                            fields = listOf(ItemFields.TAGS),
                            enableImages = false,
                            enableUserData = false,
                        ),
                    ).content.items
                    // The server ignores punctuation
                    .filter { item -> item.tags.orEmpty().any { it.trim().lowercase() in tags } }
                    .associate { it.id.toHiddenId() to it.type.serialName }
            } catch (ex: ApiClientException) {
                Timber.w(ex, "Could not get tagged items")
                null
            }
        }

        /**
         * Returns null if it worked, or else why not
         *
         * @param pin only needed for [everyone]
         */
        suspend fun hide(
            item: BaseItem,
            everyone: Boolean,
            pin: String?,
        ): CompanionError? {
            val user = serverRepository.currentUser ?: return CompanionError(null, 401)
            val itemId = item.hideableId ?: return CompanionError(null, 400)
            val body = json.encodeToString(HideRequest(itemId.toHiddenId(), everyone, pin))
            val answer = companionService.send("api/hidden/hide", "POST", body)
            if (answer is CompanionAnswer.Success) {
                val type = if (itemId == item.id) item.type else BaseItemKind.SERIES
                hiddenItems.add(user.id, itemId, type.serialName)
                pageCache.clear()
                mediaManagementService.reportRemoved(item)
            }
            return (answer as? CompanionAnswer.Failure)?.error
        }

        /**
         * Returns null if it worked, or else why not
         */
        suspend fun show(
            itemId: UUID,
            pin: String,
        ): CompanionError? {
            val user = serverRepository.currentUser ?: return CompanionError(null, 401)
            val answer = companionService.send("api/hidden/show", "POST", json.encodeToString(ShowRequest(itemId.toHiddenId(), pin)))
            if (answer is CompanionAnswer.Success) {
                hiddenItems.remove(user.id, itemId)
                pageCache.clear()
            }
            return (answer as? CompanionAnswer.Failure)?.error
        }

        /**
         * Set the PIN for the first time. It can only be changed on the companion's web page.
         */
        suspend fun createPin(pin: String): CompanionError? {
            val answer = companionService.send("api/hidden/pin", "PUT", json.encodeToString(PinRequest(pin)))
            if (answer is CompanionAnswer.Success) _pin.value = HiddenPin.SET
            return (answer as? CompanionAnswer.Failure)?.error
        }

        /**
         * Get everything that the current user has hidden
         */
        suspend fun unlock(pin: String): UnlockResult =
            when (val answer = companionService.send("api/hidden/unlock", "POST", json.encodeToString(PinRequest(pin)))) {
                is CompanionAnswer.Failure -> {
                    UnlockResult.Failure(answer.error)
                }

                is CompanionAnswer.Success -> {
                    try {
                        val found = json.decodeFromString<List<HiddenEntry>>(answer.text)
                        UnlockResult.Success(found.mapNotNull { entry -> entry.id.toUUIDOrNull()?.let { it to entry.everyone } })
                    } catch (ex: IllegalArgumentException) {
                        Timber.w(ex, "Unexpected hidden items")
                        UnlockResult.Failure(CompanionError(null, 500))
                    }
                }
            }

        companion object {
            const val TAG = "hidden"
        }
    }

private val HIDEABLE_TYPES = listOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.BOX_SET)

/**
 * What would be hidden for this item, which is the whole show for an episode. Null if it can't be.
 */
val BaseItem.hideableId: UUID?
    get() =
        when (type) {
            in HIDEABLE_TYPES -> id
            BaseItemKind.SEASON, BaseItemKind.EPISODE -> data.seriesId
            else -> null
        }

enum class HiddenPin {
    UNKNOWN,
    SET,
    CAN_CREATE,

    /** Someone else has to create it */
    MISSING,
}

sealed interface UnlockResult {
    /** Item ids, and whether each is hidden for everyone */
    data class Success(
        val items: List<Pair<UUID, Boolean>>,
    ) : UnlockResult

    data class Failure(
        val error: CompanionError,
    ) : UnlockResult
}

@Serializable
private data class HiddenResponse(
    val items: Map<String, String>,
    val pin: Boolean = false,
    val admin: Boolean = false,
)

@Serializable
private data class HiddenEntry(
    val id: String,
    val everyone: Boolean,
)

@Serializable
private data class HideRequest(
    val id: String,
    val everyone: Boolean,
    val pin: String?,
)

@Serializable
private data class ShowRequest(
    val id: String,
    val pin: String,
)

@Serializable
private data class PinRequest(
    val pin: String,
)

/**
 * Everything except this item and, if it's an episode, anything else from its show
 */
fun List<BaseItem?>.withoutHidden(item: BaseItem): List<BaseItem?> {
    val hidden = item.hideableId ?: return this
    return filterNot { it != null && (it.id == item.id || it.id == hidden || it.data.seriesId == hidden) }
}
