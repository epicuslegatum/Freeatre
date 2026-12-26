package com.github.damontecres.wholphin.services

import android.content.Context
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BlackholeDecoder
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.github.damontecres.wholphin.util.WholphinDispatchers
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Saves images onto the TV, so that they don't have to come from the server while scrolling
 */
@OptIn(ExperimentalCoilApi::class)
@Singleton
class ImagePreloader
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
    ) {
        private val done = ConcurrentHashMap.newKeySet<String>()

        /**
         * Goes slowly enough to not get in the way of what's on screen. Cancel it to stop.
         */
        suspend fun prepare(urls: List<String>) =
            withContext(WholphinDispatchers.IO) {
                val loader = SingletonImageLoader.get(context)
                val cache = loader.diskCache ?: return@withContext
                val waiting = urls.distinct().filter { it !in done }
                Timber.d("Preparing %s images", waiting.size)
                for (some in waiting.chunked(AT_ONCE)) {
                    // Otherwise the first ones would be deleted to make room for the last
                    if (cache.size > cache.maxSize * MOST_OF_CACHE) return@withContext
                    val missing = some.filter { url -> cache.openSnapshot(url).also { it?.close() } == null }
                    coroutineScope {
                        missing
                            .map { url ->
                                async {
                                    loader.execute(
                                        ImageRequest
                                            .Builder(context)
                                            .data(url)
                                            .memoryCachePolicy(CachePolicy.DISABLED)
                                            // Only the file is wanted
                                            .decoderFactory(BlackholeDecoder.Factory())
                                            .build(),
                                    )
                                }
                            }.awaitAll()
                    }
                    done += some
                    if (missing.isNotEmpty()) delay(PAUSE_MS)
                }
            }

        companion object {
            private const val AT_ONCE = 2
            private const val PAUSE_MS = 20L
            private const val MOST_OF_CACHE = .8
        }
    }
