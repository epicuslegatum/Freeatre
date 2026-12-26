package com.github.damontecres.wholphin.services

import android.content.Context
import android.util.LruCache
import com.github.damontecres.wholphin.data.ServerRepository
import com.github.damontecres.wholphin.util.WholphinDispatchers
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.model.api.BaseItemDto
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Remembers what pages looked like, so that they can open straight away and then update
 */
@Singleton
class PageCache
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val serverRepository: ServerRepository,
    ) {
        private val json = Json { ignoreUnknownKeys = true }
        private val memory = LruCache<String, String>(8)
        private val mutex = Mutex()
        private val folder get() = File(context.cacheDir, "pages")

        /**
         * Identifies something for the current user, or null if nobody is signed in
         */
        fun key(
            kind: String,
            vararg parts: Any?,
        ): String? =
            serverRepository.currentUser?.let { user ->
                val name = (listOf(user.serverId, user.id) + parts).joinToString("/")
                "$kind-${UUID.nameUUIDFromBytes(name.toByteArray())}"
            }

        suspend fun getPage(key: String): CachedPage? =
            getText(key)?.let {
                try {
                    json.decodeFromString<CachedPage>(it)
                } catch (ex: IllegalArgumentException) {
                    // Such as from an older version of the app
                    Timber.w(ex, "Could not read saved page")
                    remove(key)
                    null
                }
            }

        suspend fun putPage(
            key: String,
            page: CachedPage,
        ) = putText(key, json.encodeToString(page))

        suspend fun getText(key: String): String? =
            memory.get(key) ?: onDisk {
                File(folder, key).takeIf { it.exists() }?.readText()?.also { memory.put(key, it) }
            }

        suspend fun putText(
            key: String,
            text: String,
        ) {
            if (memory.get(key) == text) return
            memory.put(key, text)
            onDisk {
                folder.mkdirs()
                // So that it's never left half written
                val temporary = File(folder, "$key.tmp")
                temporary.writeText(text)
                temporary.renameTo(File(folder, key))
                folder
                    .listFiles()
                    .orEmpty()
                    .sortedByDescending { it.lastModified() }
                    .drop(MAX_FILES)
                    .forEach { it.delete() }
            }
        }

        suspend fun remove(key: String) {
            memory.remove(key)
            onDisk { File(folder, key).delete() }
        }

        suspend fun removeAll(kind: String) {
            memory
                .snapshot()
                .keys
                .filter { it.startsWith("$kind-") }
                .forEach { memory.remove(it) }
            onDisk {
                folder.listFiles { _, name -> name.startsWith("$kind-") }.orEmpty().forEach { it.delete() }
            }
        }

        suspend fun clear() {
            memory.evictAll()
            onDisk { folder.listFiles().orEmpty().forEach { it.delete() } }
        }

        private suspend fun <R> onDisk(block: () -> R): R? =
            withContext(WholphinDispatchers.IO) {
                mutex.withLock {
                    try {
                        block()
                    } catch (ex: IOException) {
                        Timber.w(ex, "Saved pages aren't available")
                        null
                    }
                }
            }

        companion object {
            /** Enough to fill the screen, and quick to read */
            const val MAX_ITEMS = 60
            private const val MAX_FILES = 60
        }
    }

/**
 * @param parent what the page is for, such as the library
 */
@Serializable
data class CachedPage(
    val rows: List<CachedRow>,
    val parent: BaseItemDto? = null,
)

/**
 * The start of a list
 *
 * @param total how many there are altogether
 */
@Serializable
data class CachedRow(
    val items: List<BaseItemDto>,
    val total: Int = items.size,
)
