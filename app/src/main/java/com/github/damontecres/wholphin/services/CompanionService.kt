package com.github.damontecres.wholphin.services

import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.data.model.GrabStatus
import com.github.damontecres.wholphin.data.model.WantedItem
import com.github.damontecres.wholphin.data.model.WantedSeason
import com.github.damontecres.wholphin.services.hilt.StandardOkHttpClient
import com.github.damontecres.wholphin.ui.toServerString
import com.github.damontecres.wholphin.util.WholphinDispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Talks to the Freeatre companion, which runs on the same computer as Jellyfin
 *
 * Everything still works without it, so errors just mean having nothing to add.
 */
@Singleton
class CompanionService
    @Inject
    constructor(
        @StandardOkHttpClient okHttpClient: OkHttpClient,
        private val serverRepository: ServerRepository,
        private val pageCache: PageCache,
    ) {
        // Pages wait for this, so don't let it hold them up for long
        private val client =
            okHttpClient
                .newBuilder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .callTimeout(6, TimeUnit.SECONDS)
                .build()

        private val json = Json { ignoreUnknownKeys = true }
        private val cache = ConcurrentHashMap<String, Pair<TimeSource.Monotonic.ValueTimeMark, String>>()

        @Volatile
        private var avoidUntil: TimeSource.Monotonic.ValueTimeMark? = null

        suspend fun getComingSoon(): List<WantedItem> = getList("coming-soon")

        /**
         * Get what isn't in a film or TV library yet, or null if the companion can't say
         */
        suspend fun getForLibrary(libraryId: UUID): List<WantedItem>? =
            getListOrNull<WantedItem>("library/${libraryId.toPath()}")?.also { items ->
                pageCache.key(CACHE_KIND, libraryId)?.let { pageCache.putText(it, json.encodeToString(items)) }
            }

        /**
         * What [getForLibrary] returned last time, or null if there wasn't one
         */
        suspend fun getLastForLibrary(libraryId: UUID): List<WantedItem>? =
            try {
                pageCache
                    .key(CACHE_KIND, libraryId)
                    ?.let { pageCache.getText(it) }
                    ?.let { json.decodeFromString(it) }
            } catch (ex: IllegalArgumentException) {
                Timber.w(ex, "Could not read saved wanted items")
                null
            }

        suspend fun getForSeries(seriesId: UUID): List<WantedSeason> = getList("show/${seriesId.toPath()}")

        /**
         * Whether the current user wants to see things that aren't in Jellyfin yet, or null if the companion can't say
         */
        suspend fun isWantedShown(): Boolean? = requestChoice(null)

        /**
         * Returns the new value like [isWantedShown]
         */
        suspend fun setWantedShown(shown: Boolean): Boolean? =
            requestChoice(WantedChoice(shown)).also {
                cache.clear()
                pageCache.removeAll(CACHE_KIND)
            }

        private suspend fun requestChoice(change: WantedChoice?): Boolean? =
            try {
                val user = serverRepository.currentUser ?: throw IOException("Not signed in")
                val body = change?.let { json.encodeToString(it) }
                json.decodeFromString<WantedChoice>(request("api/wanted/people/${user.id.toPath()}", "PUT", body)).shown
            } catch (ex: IOException) {
                Timber.w(ex, "Could not get or change whether wanted items are shown")
                null
            }

        /**
         * How downloading something is going, or null if the companion can't say
         *
         * @param source [WantedItem.source] or [WantedItem.seasonSource]
         */
        suspend fun getGrabStatus(source: String): GrabStatus? = getOrNull("api/wanted/grab/$source")?.let { readGrabStatus(it) }

        /**
         * Have Sonarr or Radarr look for something now
         */
        suspend fun grab(source: String): Pair<GrabStatus?, CompanionError?> =
            when (val answer = send("api/wanted/grab/$source", "POST", "{}")) {
                is CompanionAnswer.Failure -> null to answer.error
                is CompanionAnswer.Success -> readGrabStatus(answer.text) to null
            }

        private fun readGrabStatus(text: String): GrabStatus? =
            try {
                json.decodeFromString<GrabStatus>(text)
            } catch (ex: IllegalArgumentException) {
                Timber.w(ex, "Unexpected download status")
                null
            }

        /**
         * Lists of wanted items will be asked for again, since something about them has changed
         */
        fun forgetWanted() = cache.clear()

        /**
         * How cards should look, or null if the companion can't say
         */
        suspend fun getLook(): String? = getOrNull("api/look")

        /**
         * Which images to use on cards, or null if the companion can't say
         */
        suspend fun getArt(): String? = getOrNull("api/art")

        /** Where the files that [getArt] mentions are */
        val artUrl: String? get() = getUrl("api/art/file/")?.toString()

        /**
         * What the current user has hidden, or null if the companion can't say
         */
        suspend fun getHidden(): String? = getOrNull("api/hidden")

        /**
         * Ask for a change, finding out why if it isn't made
         */
        suspend fun send(
            path: String,
            method: String,
            body: String,
        ): CompanionAnswer =
            try {
                CompanionAnswer.Success(request(path, method, body))
            } catch (ex: CompanionException) {
                Timber.w(ex, "Companion refused %s", path)
                CompanionAnswer.Failure(CompanionError(ex.reason, ex.code))
            } catch (ex: IOException) {
                Timber.w(ex, "Could not ask for %s", path)
                CompanionAnswer.Failure(CompanionError(null, null))
            }

        private suspend fun getOrNull(path: String): String? {
            if (avoidUntil?.hasNotPassedNow() == true) return null
            return try {
                request(path)
            } catch (ex: IOException) {
                // Not avoided afterwards, since older companions don't have this
                Timber.w(ex, "Could not get %s", path)
                null
            }
        }

        suspend fun getStatus(): CompanionStatus =
            try {
                val status = json.decodeFromString<StatusResponse>(request("control/status"))
                if (status.running) CompanionStatus.RUNNING else CompanionStatus.STOPPED
            } catch (ex: IOException) {
                Timber.w(ex, "Could not get companion status")
                CompanionStatus.UNREACHABLE
            }

        /**
         * Restart the companion and wait for it to come back
         */
        suspend fun restart(): CompanionStatus {
            try {
                request("control/restart", "POST", "{}")
            } catch (ex: IOException) {
                Timber.w(ex, "Could not restart companion")
                return getStatus()
            }
            cache.clear()
            repeat(10) {
                delay(2.seconds)
                if (getStatus() == CompanionStatus.RUNNING) {
                    avoidUntil = null
                    return CompanionStatus.RUNNING
                }
            }
            return CompanionStatus.STOPPED
        }

        private suspend inline fun <reified T> getList(path: String): List<T> = getListOrNull<T>(path).orEmpty()

        private suspend inline fun <reified T> getListOrNull(path: String): List<T>? {
            if (avoidUntil?.hasNotPassedNow() == true) return null
            val key = "${serverRepository.currentUser?.id}/$path"
            return try {
                val cached = cache[key]?.takeIf { (expires, _) -> expires.hasNotPassedNow() }?.second
                val response = cached ?: request("api/wanted/$path")
                json.decodeFromString<List<T>>(response).also {
                    if (cached == null) cache[key] = (TimeSource.Monotonic.markNow() + CACHE_TIME) to response
                }
            } catch (ex: IOException) {
                // Don't make every page wait if it's off
                Timber.w(ex, "Companion failed for %s", path)
                avoidUntil = TimeSource.Monotonic.markNow() + AVOID_TIME
                null
            } catch (ex: IllegalArgumentException) {
                Timber.e(ex, "Unexpected companion response for %s", path)
                null
            }
        }

        private suspend fun request(
            path: String,
            method: String = "GET",
            body: String? = null,
        ): String =
            withContext(WholphinDispatchers.IO) {
                val url = getUrl(path) ?: throw IOException("No server")
                val user = serverRepository.currentUser
                val token = user?.accessToken?.decrypted ?: throw IOException("Not signed in")
                val request =
                    Request
                        .Builder()
                        .url(url)
                        .header("X-Freeatre-Token", token)
                        .header("X-Freeatre-User", user.id.toServerString())
                        .apply { if (body != null) method(method, body.toRequestBody("application/json".toMediaType())) }
                        .build()
                client.newCall(request).execute().use { response ->
                    val text = response.body.string()
                    if (!response.isSuccessful) throw CompanionException(response.code, readReason(text))
                    text
                }
            }

        private fun readReason(text: String): String? =
            try {
                json.decodeFromString<ErrorResponse>(text).error
            } catch (_: IllegalArgumentException) {
                null
            }

        private fun getUrl(path: String): HttpUrl? =
            serverRepository.currentServer?.url?.toHttpUrlOrNull()?.let { server ->
                HttpUrl
                    .Builder()
                    .scheme("http")
                    .host(server.host)
                    .port(PORT)
                    .addPathSegments(path)
                    .build()
            }

        private fun UUID.toPath() = toString().replace("-", "")

        companion object {
            const val PORT = 8765
            private const val CACHE_KIND = "wanted"
            private val CACHE_TIME = 5.minutes
            private val AVOID_TIME = 1.minutes
        }
    }

sealed interface CompanionAnswer {
    data class Success(
        val text: String,
    ) : CompanionAnswer

    data class Failure(
        val error: CompanionError,
    ) : CompanionAnswer
}

/**
 * @param reason in words for the user, if it gave one
 * @param code the HTTP status, or null if it couldn't be reached
 */
data class CompanionError(
    val reason: String?,
    val code: Int?,
)

private class CompanionException(
    val code: Int,
    val reason: String?,
) : IOException("Companion returned $code")

@Serializable
private data class ErrorResponse(
    val error: String,
)

enum class CompanionStatus {
    RUNNING,
    STOPPED,
    UNREACHABLE,
}

@Serializable
private data class WantedChoice(
    val shown: Boolean,
)

@Serializable
private data class StatusResponse(
    val running: Boolean,
)
