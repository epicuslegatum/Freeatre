package com.github.damontecres.wholphin.services

import android.content.Context
import androidx.core.content.edit
import com.github.damontecres.wholphin.data.ServerRepository
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What each person has hidden, remembered so that nothing shows while waiting for or without the companion
 *
 * Kept apart from [HiddenService] because every request to the server needs this. Lists are ids like the
 * server's, without dashes, and types.
 */
@Singleton
class HiddenItems
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val serverRepository: Lazy<ServerRepository>,
    ) {
        private class Person(
            @Volatile var items: Map<String, String>?,
        ) {
            val ready = CountDownLatch(1)
        }

        private val people = ConcurrentHashMap<UUID, Person>()
        private val saved by lazy { context.getSharedPreferences("hidden_items", Context.MODE_PRIVATE) }

        /**
         * What the current user has hidden. This can wait for a moment the first time that they sign in.
         */
        fun current(): Map<String, String> {
            val userId = serverRepository.get().currentUser?.id ?: return emptyMap()
            val person = person(userId)
            if (person.items == null) person.ready.await(FIRST_WAIT_SECONDS, TimeUnit.SECONDS)
            return person.items.orEmpty()
        }

        fun isKnown(userId: UUID): Boolean = person(userId).items != null

        /**
         * Returns whether it's different
         */
        fun set(
            userId: UUID,
            items: Map<String, String>,
        ): Boolean {
            val person = person(userId)
            val changed = person.items.orEmpty() != items
            if (changed || person.items == null) {
                person.items = items
                saved.edit { putString(userId.toString(), Json.encodeToString(items)) }
            }
            person.ready.countDown()
            return changed
        }

        fun add(
            userId: UUID,
            itemId: UUID,
            type: String,
        ) = set(userId, person(userId).items.orEmpty() + (itemId.toHiddenId() to type))

        fun remove(
            userId: UUID,
            itemId: UUID,
        ) = set(userId, person(userId).items.orEmpty() - itemId.toHiddenId())

        /**
         * Stop waiting, since there's no way to find out at the moment
         */
        fun giveUp(userId: UUID) = person(userId).ready.countDown()

        private fun person(userId: UUID): Person =
            people.getOrPut(userId) {
                val items =
                    try {
                        saved.getString(userId.toString(), null)?.let { Json.decodeFromString<Map<String, String>>(it) }
                    } catch (ex: IllegalArgumentException) {
                        Timber.e(ex, "Could not read hidden items")
                        null
                    }
                Person(items)
            }

        companion object {
            private const val FIRST_WAIT_SECONDS = 5L
        }
    }

fun UUID.toHiddenId() = toString().replace("-", "")

/**
 * Leaves hidden items out of the server's lists, wherever in the app they're for
 *
 * Asking for one item by its own address still works, and so does anything within a hidden item.
 */
class HiddenInterceptor(
    private val getHidden: () -> Map<String, String>,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.method != "GET" || !isList(request.url) || isForHidden(request.url)) return chain.proceed(request)
        val hidden = getHidden()
        if (hidden.isEmpty() || isWithin(request.url, hidden.keys)) return chain.proceed(request)

        val response = chain.proceed(request.newBuilder().url(excludeHidden(request.url, hidden)).build())
        if (!response.isSuccessful) return response
        val type = response.body.contentType()
        val text = response.body.string()
        return response.newBuilder().body(removeHidden(text, hidden.keys).toResponseBody(type)).build()
    }
}

/** [HiddenService] looking for them, which would otherwise wait for itself */
private fun isForHidden(url: HttpUrl) = url.queryParameterValues("tags").any { it.orEmpty().contains(HiddenService.TAG) }

private val LISTS =
    listOf(
        listOf("Items"),
        listOf("Items", "Latest"),
        listOf("Items", "Suggestions"),
        listOf("UserItems", "Resume"),
        listOf("Shows", "NextUp"),
        listOf("Shows", "Upcoming"),
        listOf("Search", "Hints"),
    )

internal fun isList(url: HttpUrl): Boolean {
    val path = url.pathSegments
    // The items in a playlist are left alone because they're edited by their positions
    if (path.size >= 3 && path[path.size - 3].equals("Playlists", true)) return false
    if (path.last().equals("Similar", true)) return true
    return LISTS.any { list ->
        path.size >= list.size && path.takeLast(list.size).zip(list).all { (a, b) -> a.equals(b, true) }
    }
}

/**
 * Whether it's asking for what's inside a hidden item, such as the films in a collection
 */
internal fun isWithin(
    url: HttpUrl,
    hidden: Set<String>,
): Boolean =
    url.queryParameterNames
        .filterNot { it.equals("ids", true) || it.equals("excludeItemIds", true) }
        .any { name -> url.queryParameterValues(name).any { it.orEmpty().replace("-", "").lowercase() in hidden } }

/**
 * Has the server leave them out where it can, so that its totals and pages are right
 */
internal fun excludeHidden(
    url: HttpUrl,
    hidden: Map<String, String>,
): HttpUrl {
    if (!url.pathSegments.last().equals("Items", true) || "ids" in url.queryParameterNames) return url

    fun values(name: String) = url.queryParameterValues(name).flatMap { it.orEmpty().split(",") }.filter { it.isNotBlank() }
    val types = values("includeItemTypes").map { it.lowercase() }
    val current = values(EXCLUDE)
    // Servers refuse addresses over 8 KB. Any that don't fit still get removed from the answer
    val room = (MAX_URL - url.toString().length) / (ID_LENGTH + 1)
    val new =
        hidden
            .filterValues { types.isEmpty() || it.lowercase() in types }
            .keys
            .take(room.coerceAtLeast(0))
    if (new.isEmpty()) return url
    return url
        .newBuilder()
        .removeAllQueryParameters(EXCLUDE)
        .addEncodedQueryParameter(EXCLUDE, (current + new).joinToString(","))
        .build()
}

/**
 * Takes out any that are left, such as episodes of hidden shows
 */
internal fun removeHidden(
    text: String,
    hidden: Set<String>,
): String {
    // Reading it all is slow, and there's usually nothing to do
    if (!mentions(text, hidden)) return text
    return try {
        when (val json = Json.parseToJsonElement(text)) {
            is JsonArray -> JsonArray(json.filterNot { it.isHidden(hidden) })
            is JsonObject -> json.withoutHidden(hidden)
            else -> json
        }.toString()
    } catch (ex: IllegalArgumentException) {
        Timber.w(ex, "Could not check a list for hidden items")
        text
    }
}

/**
 * Whether any of these ids are in some text, going through it only once however many there are
 */
internal fun mentions(
    text: String,
    ids: Set<String>,
): Boolean {
    var start = 0
    for (at in 0..text.length) {
        val char = if (at < text.length) text[at] else ' '
        if (char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F') continue
        if (at - start == ID_LENGTH && text.substring(start, at).lowercase() in ids) return true
        start = at + 1
    }
    return false
}

private fun JsonObject.withoutHidden(hidden: Set<String>): JsonObject {
    val name = listOf("Items", "SearchHints").firstOrNull { this[it] is JsonArray } ?: return this
    val all = this[name] as JsonArray
    val left = all.filterNot { it.isHidden(hidden) }
    val result = toMutableMap()
    result[name] = JsonArray(left)
    // If this isn't everything, then the total is needed for finding the right pages
    if ((this["TotalRecordCount"] as? JsonPrimitive)?.intOrNull == all.size) {
        result["TotalRecordCount"] = JsonPrimitive(left.size)
    }
    return JsonObject(result)
}

private fun JsonElement.isHidden(hidden: Set<String>): Boolean =
    this is JsonObject &&
        listOf("Id", "ItemId", "SeriesId").any { name ->
            (this[name] as? JsonPrimitive)?.contentOrNull?.replace("-", "")?.lowercase() in hidden
        }

private const val EXCLUDE = "excludeItemIds"
private const val MAX_URL = 7500
private const val ID_LENGTH = 32
