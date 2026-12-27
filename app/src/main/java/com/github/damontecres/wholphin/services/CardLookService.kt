package com.github.damontecres.wholphin.services

import android.content.Context
import com.github.damontecres.wholphin.data.model.CardArtwork
import com.github.damontecres.wholphin.data.model.CardArtworks
import com.github.damontecres.wholphin.data.model.CardLook
import com.github.damontecres.wholphin.util.WholphinDispatchers
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps the [CardLook] up to date with the companion, and remembers it for when that's off
 */
@Singleton
class CardLookService
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val companionService: CompanionService,
    ) {
        private val json =
            Json {
                ignoreUnknownKeys = true
                coerceInputValues = true
                encodeDefaults = true
            }
        private val file get() = File(context.filesDir, "card_look.json")
        private val _look = MutableStateFlow(CardLook())
        val look: StateFlow<CardLook> = _look.asStateFlow()

        private val artFile get() = File(context.filesDir, "card_art.json")
        private val _artwork = MutableStateFlow(CardArtworks())
        val artwork: StateFlow<CardArtworks> = _artwork.asStateFlow()

        @Volatile
        private var savedArtwork = ""

        init {
            CoroutineScope(SupervisorJob() + WholphinDispatchers.IO).launch {
                try {
                    if (file.exists()) {
                        val saved = json.decodeFromString<CardLook>(file.readText()).coerced()
                        // Unless the companion answered first
                        _look.compareAndSet(CardLook(), saved)
                    }
                    if (artFile.exists()) {
                        _artwork.compareAndSet(CardArtworks(), json.decodeFromString<CardArtworks>(artFile.readText()))
                    }
                } catch (ex: IOException) {
                    Timber.w(ex, "Could not read saved look")
                } catch (ex: IllegalArgumentException) {
                    Timber.w(ex, "Could not read saved look")
                }
            }
        }

        /**
         * Watch for changes until cancelled, more often while someone is making them
         */
        suspend fun follow() {
            var known = ""
            while (true) {
                val latest = refresh()
                val art = latest?.art?.toString().orEmpty()
                if (art != known && refreshArtwork()) {
                    known = art
                }
                delay(if (latest?.changing == true) 3.seconds else 20.seconds)
            }
        }

        /**
         * Returns whether it worked
         */
        private suspend fun refreshArtwork(): Boolean {
            val base = companionService.artUrl ?: return false
            val response = companionService.getArt() ?: return false
            val new =
                try {
                    val decoded = json.decodeFromString<ArtResponse>(response)
                    val items =
                        decoded
                            .items
                            .mapNotNull { (id, artwork) -> id.toUUIDOrNull()?.let { it to artwork } }
                            .toMap()
                    CardArtworks(base, items, decoded.sized)
                } catch (ex: IllegalArgumentException) {
                    Timber.w(ex, "Unexpected artwork")
                    return false
                }
            // Compared as text because comparing the objects crashes Android's lint, which stops the build
            val text = json.encodeToString(new)
            if (text != savedArtwork) {
                savedArtwork = text
                _artwork.value = new
                save(artFile, text)
            }
            return true
        }

        private suspend fun save(
            file: File,
            text: String,
        ) = withContext(WholphinDispatchers.IO) {
            try {
                file.writeText(text)
            } catch (ex: IOException) {
                Timber.w(ex, "Could not save %s", file.name)
            }
        }

        /**
         * Check for changes once. Returns what the companion said, or null if it can't be reached.
         */
        suspend fun refresh(): LookResponse? {
            val response = companionService.getLook() ?: return null
            val new =
                try {
                    json.decodeFromString<LookResponse>(response)
                } catch (ex: IllegalArgumentException) {
                    Timber.w(ex, "Unexpected look")
                    return null
                }
            val look = new.look.coerced()
            if (look != _look.value) {
                _look.value = look
                save(file, json.encodeToString(look))
            }
            return new
        }
    }

@Serializable
data class LookResponse(
    val look: CardLook,
    /** Whether it's likely to change again soon */
    val changing: Boolean = false,
    /** Different whenever the artwork is */
    val art: Long? = null,
)

@Serializable
private data class ArtResponse(
    val items: Map<String, CardArtwork>,
    val sized: Boolean = false,
)
