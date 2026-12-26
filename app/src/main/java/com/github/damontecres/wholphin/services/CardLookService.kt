package com.github.damontecres.wholphin.services

import android.content.Context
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

        init {
            CoroutineScope(SupervisorJob() + WholphinDispatchers.IO).launch {
                try {
                    if (file.exists()) {
                        val saved = json.decodeFromString<CardLook>(file.readText()).coerced()
                        // Unless the companion answered first
                        _look.compareAndSet(CardLook(), saved)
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
            while (true) {
                val changing = refresh() ?: false
                delay(if (changing) 3.seconds else 20.seconds)
            }
        }

        /**
         * Returns whether it's likely to change again soon, or null if the companion can't say
         */
        suspend fun refresh(): Boolean? {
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
                withContext(WholphinDispatchers.IO) {
                    try {
                        file.writeText(json.encodeToString(look))
                    } catch (ex: IOException) {
                        Timber.w(ex, "Could not save look")
                    }
                }
            }
            return new.changing
        }
    }

@Serializable
private data class LookResponse(
    val look: CardLook,
    val changing: Boolean = false,
)
