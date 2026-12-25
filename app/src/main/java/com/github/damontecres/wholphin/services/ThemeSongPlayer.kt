package com.github.damontecres.wholphin.services

import android.content.Context
import androidx.annotation.OptIn
import androidx.datastore.core.DataStore
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.github.damontecres.wholphin.preferences.AppPreferences
import com.github.damontecres.wholphin.preferences.ThemeSongVolume
import com.github.damontecres.wholphin.services.hilt.AuthOkHttpClient
import com.github.damontecres.wholphin.services.hilt.IoCoroutineScope
import com.github.damontecres.wholphin.ui.launchIO
import com.github.damontecres.wholphin.util.WholphinDispatchers
import com.github.damontecres.wholphin.util.profile.Codec
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.audioApi
import org.jellyfin.sdk.api.client.extensions.libraryApi
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Simple service to play theme song music
 */
@OptIn(UnstableApi::class)
@Singleton
class ThemeSongPlayer
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        @param:AuthOkHttpClient private val authOkHttpClient: OkHttpClient,
        private val api: ApiClient,
        @param:IoCoroutineScope private val scope: CoroutineScope,
        private val preferences: DataStore<AppPreferences>,
    ) {
        private val mutex = Mutex()
        private val state = MutableStateFlow(ThemeSongState())

        private val player: Player by lazy {
            ExoPlayer
                .Builder(context)
                .setMediaSourceFactory(
                    DefaultMediaSourceFactory(
                        OkHttpDataSource.Factory(authOkHttpClient),
                    ),
                ).build()
        }

        /**
         * Play the theme song for an item. If it's already playing, it carries on without restarting.
         */
        fun playThemeFor(
            itemId: UUID,
            owner: ThemeSongOwner = ThemeSongOwner.PAGE,
        ) {
            scope.launch {
                mutex.withLock {
                    state.value.job?.join()
                    val volumeLevel =
                        when (
                            preferences.data
                                .first()
                                .interfacePreferences.playThemeSongs
                        ) {
                            ThemeSongVolume.UNRECOGNIZED,
                            ThemeSongVolume.DISABLED,
                            -> return@withLock

                            ThemeSongVolume.LOWEST -> .05f

                            ThemeSongVolume.LOW -> .1f

                            ThemeSongVolume.MEDIUM -> .25f

                            ThemeSongVolume.HIGH -> .5f

                            ThemeSongVolume.HIGHEST -> 75f
                        }
                    if (state.value.itemId == itemId && isPlaying()) {
                        state.update { it.copy(owner = owner) }
                        return@withLock
                    }
                    val job =
                        scope.launchIO {
                            val themeSongs by api.libraryApi.getThemeSongs(itemId)
                            themeSongs.items.randomOrNull()?.let { theme ->
                                val url =
                                    api.audioApi.getUniversalAudioStreamUrl(
                                        theme.id,
                                        container =
                                            listOf(
                                                Codec.Audio.OPUS,
                                                Codec.Audio.MP3,
                                                Codec.Audio.AAC,
                                                Codec.Audio.FLAC,
                                            ),
                                    )
                                withContext(WholphinDispatchers.Main) {
                                    player.apply {
                                        stop()
                                        volume = volumeLevel
                                        setMediaItem(MediaItem.fromUri(url))
                                        prepare()
                                        play()
                                    }
                                }
                            }
                        }
                    state.update {
                        it.copy(
                            itemId = itemId,
                            job = job,
                            owner = owner,
                        )
                    }
                }
            }
        }

        private suspend fun isPlaying(): Boolean =
            withContext(WholphinDispatchers.Main) {
                player.playWhenReady &&
                    (player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY)
            }

        /**
         * Stop the theme song, but only if it still belongs to the given owner.
         *
         * Pages overlap briefly while navigating, so this prevents the page being left from stopping
         * the theme that the next page has started. A null owner always stops.
         */
        fun stop(
            owner: ThemeSongOwner? = ThemeSongOwner.PAGE,
            fadeOut: Boolean = false,
        ) {
            scope.launch {
                mutex.withLock {
                    if (owner != null && state.value.owner != owner) return@withLock
                    state.value.job?.cancelAndJoin()
                    withContext(WholphinDispatchers.Main) {
                        Timber.v("Stopping theme song")
                        if (fadeOut && player.isPlaying) {
                            val startVolume = player.volume
                            for (step in FADE_STEPS - 1 downTo 0) {
                                player.volume = startVolume * step / FADE_STEPS
                                delay(FADE_STEP_MS)
                            }
                        }
                        player.stop()
                    }
                    state.update {
                        it.copy(
                            itemId = null,
                            job = null,
                            owner = null,
                        )
                    }
                }
            }
        }

        companion object {
            private const val FADE_STEPS = 8
            private const val FADE_STEP_MS = 30L
        }
    }

/**
 * Which part of the app started the theme song
 */
enum class ThemeSongOwner {
    HOME,
    PAGE,
}

data class ThemeSongState(
    val itemId: UUID? = null,
    val job: Job? = null,
    val owner: ThemeSongOwner? = null,
)
